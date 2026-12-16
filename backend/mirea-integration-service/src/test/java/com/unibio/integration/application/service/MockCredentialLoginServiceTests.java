package com.unibio.integration.application.service;

import com.unibio.integration.adapter.out.persistence.CredentialLoginAttemptJdbcAdapter;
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
        "spring.datasource.url=jdbc:h2:mem:credential-login;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;INIT=CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.flyway.default-schema=PUBLIC"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({CredentialLoginAttemptJdbcAdapter.class, MockCredentialLoginService.class,
        MockCredentialLoginServiceTests.Configuration.class})
class MockCredentialLoginServiceTests {
    private static final Instant NOW = Instant.parse("2026-12-16T08:00:00Z");
    private static final String REFERENCE = "a".repeat(43);
    private static final String BINDING = "b".repeat(64);
    @Autowired private MockCredentialLoginService service;
    @Autowired private CredentialLoginAttemptRepository attempts;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void clear() {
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
                Clock.fixed(NOW, ZoneOffset.UTC));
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
                Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(restarted.completeMfa(REFERENCE, BINDING, "123456").authenticated()).isTrue();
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
        @Bean Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
        @Bean MockLoginPolicy policy() {
            return new MockLoginPolicy(true, Duration.ofMinutes(2), "mock.issuer", "mock-subject", "Student");
        }
    }
}
