package com.unibio.integration.application.service;

import com.unibio.integration.adapter.out.persistence.CredentialLoginAttemptJdbcAdapter;
import com.unibio.integration.adapter.out.persistence.MockBindingJdbcAdapter;
import com.unibio.integration.adapter.out.crypto.AesGcmSessionCipher;
import com.unibio.integration.adapter.out.crypto.SessionCryptoProperties;
import com.unibio.integration.application.port.in.CredentialLoginUseCase.Bind;
import com.unibio.integration.application.port.out.MockBindingRepository;
import java.util.UUID;
import com.unibio.integration.application.port.out.CredentialLoginAttemptRepository;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import static org.assertj.core.api.Assertions.*;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
@JdbcTest(properties = {
        "unibio.integration.identity.mode=mock",
        "spring.datasource.url=jdbc:h2:mem:credential-login;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;INIT=CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.flyway.default-schema=PUBLIC"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({MockBindingJdbcAdapter.class, CredentialLoginAttemptJdbcAdapter.class, MockCredentialLoginService.class,
        MockCredentialLoginServiceTests.Configuration.class})
class MockCredentialLoginServiceTests {
    private static final Instant NOW = Instant.parse("2026-12-16T08:00:00Z");
    private static final String REFERENCE = "a".repeat(43);
    private static final String BINDING = "b".repeat(64);
    @Autowired private MockCredentialLoginService service;
    @Autowired private CredentialLoginAttemptRepository attempts;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockBindingRepository bindings;

    @BeforeEach
    void clear() {
        jdbc.update("DELETE FROM mock_login_bindings");
        jdbc.update("DELETE FROM mock_binding_owners");
        jdbc.update("DELETE FROM credential_login_attempts");
        jdbc.update("DELETE FROM credential_login_locks");
    }

    @Test
    void requiresMfaAndPersistsOnlyHashes() {
        var challenge = service.login(REFERENCE, BINDING, "student", "mock-password");
        assertThat(challenge.authenticated()).isFalse();
        assertThat(challenge.profile()).isNull();
        assertThat(challenge.expiresAt()).isEqualTo(NOW.plusSeconds(120));
        String stored = jdbc.queryForList("SELECT * FROM credential_login_attempts").toString();
        assertThat(stored).doesNotContain(REFERENCE, "student", "mock-password", "123456");
        var authenticated = service.completeMfa(REFERENCE, BINDING, "123456");
        assertThat(authenticated.authenticated()).isTrue();
        assertThat(authenticated.externalSubject()).isEqualTo("mock-subject");
        assertThatThrownBy(() -> service.completeMfa(REFERENCE, BINDING, "123456"))
                .isInstanceOf(UniversityIdentityException.class);
    }

    @Test
    void wrongCodeConsumesBudgetAndLocksAfterFiveFailures() {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> service.completeMfa(REFERENCE, BINDING, "000000"))
                    .isInstanceOf(UniversityIdentityException.class);
        }
        assertThat(jdbc.queryForObject("SELECT failures FROM credential_login_attempts", Integer.class))
                .isEqualTo(5);
        assertThatThrownBy(() -> service.completeMfa(REFERENCE, BINDING, "123456"))
                .isInstanceOf(UniversityIdentityException.class);
    }

    @Test
    void malformedCodeAlsoConsumesRpcBudgetAfterBrowserCheck() {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        assertThatThrownBy(() -> service.completeMfa(REFERENCE, BINDING, ""))
                .isInstanceOf(UniversityIdentityException.class);
        assertThat(jdbc.queryForObject("SELECT failures FROM credential_login_attempts", Integer.class)).isOne();
    }

    @Test
    void anotherBrowserCannotCompleteOrConsumeChallenge() {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        assertThatThrownBy(() -> service.completeMfa(REFERENCE, "c".repeat(64), "123456"))
                .isInstanceOf(UniversityIdentityException.class);
        assertThat(service.completeMfa(REFERENCE, BINDING, "123456").authenticated()).isTrue();
    }

    @Test
    void expiredChallengeIsRejected() {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        jdbc.update("UPDATE credential_login_attempts SET expires_at = ?", java.sql.Timestamp.from(NOW));
        assertThatThrownBy(() -> service.completeMfa(REFERENCE, BINDING, "123456"))
                .isInstanceOf(UniversityIdentityException.class);
    }

    @Test
    void badPasswordsAreCountedAndNewAttemptsAreLimited() {
        for (int i = 0; i < 5; i++) {
            String reference = String.valueOf(i).repeat(43);
            assertThatThrownBy(() -> service.login(reference, BINDING, "student", "wrong-password"))
                    .isInstanceOf(UniversityIdentityException.class);
        }
        assertThatThrownBy(() -> service.login(REFERENCE, BINDING, "student", "mock-password"))
                .isInstanceOf(UniversityIdentityException.class);
        assertThat(attempts.countRecent(hash("student"), NOW.minusSeconds(60))).isEqualTo(5);
    }

    @Test
    void loginWithoutMfaIsSupportedWhenUpstreamDoesNotRequireIt() {
        var withoutMfa = new MockCredentialLoginService(attempts,
                new MockLoginPolicy(false, Duration.ofMinutes(2), "mock.issuer", "mock-subject", "Student"),
                Clock.fixed(NOW, ZoneOffset.UTC), bindings);
        assertThat(withoutMfa.login(REFERENCE, BINDING, "student", "mock-password").authenticated()).isTrue();
        assertThatThrownBy(() -> service.completeMfa(REFERENCE, BINDING, "123456"))
                .isInstanceOf(UniversityIdentityException.class);
    }

    @Test
    void concurrentMfaCompletionHasExactlyOneSuccess() throws Exception {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> complete = () -> {
                start.await();
                try {
                    return service.completeMfa(REFERENCE, BINDING, "123456").authenticated();
                } catch (UniversityIdentityException exception) {
                    return false;
                }
            };
            var first = executor.submit(complete);
            var second = executor.submit(complete);
            start.countDown();
            assertThat(java.util.List.of(first.get(5, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(5, java.util.concurrent.TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
    }

    @Test
    void newServiceInstanceCanCompletePersistedChallenge() {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        var restarted = new MockCredentialLoginService(attempts,
                new MockLoginPolicy(true, Duration.ofMinutes(2), "mock.issuer", "mock-subject", "Student"),
                Clock.fixed(NOW, ZoneOffset.UTC), bindings);
        assertThat(restarted.completeMfa(REFERENCE, BINDING, "123456").authenticated()).isTrue();
    }

    @Test
    void encryptedPendingIsBoundToOwnerAttemptBrowserAndVersion() {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mock_login_bindings", Integer.class)).isZero();
        var login = service.completeMfa(REFERENCE, BINDING, "123456");
        assertThat(login.verifiedMockMfa()).isTrue();
        UUID ref = login.pendingReference();
        UUID user = UUID.randomUUID();
        String stored = jdbc.queryForList("SELECT * FROM mock_login_bindings").toString();
        assertThat(stored).doesNotContain("mock-subject", ref.toString(), BINDING, "mock-password");
        for (var invalid : java.util.List.of(
                new Bind(ref, hash("wrong"), BINDING, "mock.issuer", "mock-subject", user, 1),
                new Bind(ref, hash(REFERENCE), "a".repeat(64), "mock.issuer", "mock-subject", user, 1),
                new Bind(ref, hash(REFERENCE), BINDING, "mock.issuer", "another", user, 1),
                new Bind(UUID.randomUUID(), hash(REFERENCE), BINDING, "mock.issuer", "mock-subject", user, 1))) {
            assertThatThrownBy(() -> service.bind(invalid)).isInstanceOf(UniversityIdentityException.class);
        }
        var bind = new Bind(ref, hash(REFERENCE), BINDING, "mock.issuer", "mock-subject", user, 1);
        var receipt = service.bind(bind);
        assertThat(service.bind(bind)).isEqualTo(receipt);
        assertThatThrownBy(() -> service.bind(new Bind(ref, hash(REFERENCE), BINDING, "mock.issuer",
                "mock-subject", UUID.randomUUID(), 1))).isInstanceOf(UniversityIdentityException.class);
        assertThatThrownBy(() -> service.bind(new Bind(ref, hash(REFERENCE), BINDING, "mock.issuer",
                "mock-subject", user, 2))).isInstanceOf(UniversityIdentityException.class);
        String next = "y".repeat(43);
        service.login(next, BINDING, "student", "mock-password");
        UUID ref2 = service.completeMfa(next, BINDING, "123456").pendingReference();
        assertThatThrownBy(() -> service.bind(new Bind(ref2, hash(next), BINDING, "mock.issuer",
                "mock-subject", UUID.randomUUID(), 2))).isInstanceOf(UniversityIdentityException.class);
        assertThat(service.bind(new Bind(ref2, hash(next), BINDING, "mock.issuer",
                "mock-subject", user, 2)).id()).isNotEqualTo(receipt.id());
        assertThatThrownBy(() -> service.bind(bind)).isInstanceOf(UniversityIdentityException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM external_sessions", Integer.class)).isZero();
    }

    @Test
    void concurrentExactBindReturnsSameReceiptAndExpiryEndsRetry() throws Exception {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        var auth = service.completeMfa(REFERENCE, BINDING, "123456");
        var bind = new Bind(auth.pendingReference(), hash(REFERENCE), BINDING, "mock.issuer",
                "mock-subject", UUID.randomUUID(), 1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> service.bind(bind));
            var b = pool.submit(() -> service.bind(bind));
            assertThat(a.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(b.get(5, java.util.concurrent.TimeUnit.SECONDS));
        }
        jdbc.update("UPDATE mock_login_bindings SET bind_until = ?", java.sql.Timestamp.from(NOW));
        assertThatThrownBy(() -> service.bind(bind)).isInstanceOf(UniversityIdentityException.class);
    }

    @Test
    void configChangeCannotMoveChallengeToAnotherSubjectAfterRestart() {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        var restarted = new MockCredentialLoginService(attempts,
                new MockLoginPolicy(true, Duration.ofMinutes(2), "mock.issuer", "other", "Other"),
                Clock.fixed(NOW, ZoneOffset.UTC), bindings);
        assertThatThrownBy(() -> restarted.completeMfa(REFERENCE, BINDING, "123456"))
                .isInstanceOf(UniversityIdentityException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mock_login_bindings", Integer.class)).isZero();
    }

    @Test
    void syntheticPhotoRequiresCurrentOwnerAndUnexpiredBindAndCleanupRemovesOnlyThePayload() {
        service.login(REFERENCE, BINDING, "student", "mock-password");
        var auth = service.completeMfa(REFERENCE, BINDING, "123456");
        UUID owner = UUID.randomUUID();
        assertThat(bindings.hasCurrentBinding(owner, "mock.issuer", "mock-subject")).isFalse();
        var receipt = service.bind(new Bind(auth.pendingReference(), hash(REFERENCE), BINDING,
                "mock.issuer", "mock-subject", owner, 1));
        assertThat(bindings.hasCurrentBinding(owner, "mock.issuer", "mock-subject")).isTrue();
        assertThat(bindings.hasCurrentBinding(UUID.randomUUID(), "mock.issuer", "mock-subject")).isFalse();
        assertThat(bindings.hasCurrentBinding(owner, "mock.issuer", "other")).isFalse();
        jdbc.update("UPDATE mock_login_bindings SET session_expires_at = ?", java.sql.Timestamp.from(NOW));
        assertThat(bindings.hasCurrentBinding(owner, "mock.issuer", "mock-subject")).isFalse();
        new com.unibio.integration.adapter.out.persistence.IntegrationDataCleanup(jdbc).run(receipt.expiresAt());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mock_login_bindings", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mock_binding_owners", Integer.class)).isOne();
    }

    private static String hash(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration
    static class Configuration {
        @Bean AesGcmSessionCipher cipher() {
            var props = new SessionCryptoProperties();
            props.setKey(java.util.Base64.getEncoder().encodeToString(new byte[32]));
            return new AesGcmSessionCipher(props);
        }
        @Bean Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
        @Bean MockLoginPolicy policy() {
            return new MockLoginPolicy(true, Duration.ofMinutes(2), "mock.issuer", "mock-subject", "Student");
        }
    }
}
