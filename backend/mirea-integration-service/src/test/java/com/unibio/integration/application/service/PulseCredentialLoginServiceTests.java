package com.unibio.integration.application.service;

import com.unibio.integration.adapter.out.crypto.AesGcmSessionCipher;
import com.unibio.integration.adapter.out.crypto.SessionCryptoProperties;
import com.unibio.integration.adapter.out.persistence.CredentialLoginAttemptJdbcAdapter;
import com.unibio.integration.adapter.out.persistence.PulseLoginJdbcStore;
import com.unibio.integration.application.port.in.CredentialLoginUseCase.Bind;
import com.unibio.integration.application.port.out.ExternalSessionRepository;
import com.unibio.integration.application.port.out.PulseLoginFlow;
import com.unibio.integration.application.port.out.PulseLoginStore;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import com.unibio.integration.domain.model.ExternalSession;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import static com.unibio.integration.application.port.in.CredentialLoginUseCase.Status;
import static com.unibio.integration.application.service.PulseCredentialLoginService.*;
import static org.assertj.core.api.Assertions.*;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
@JdbcTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:pulse-login;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;INIT=CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.flyway.default-schema=PUBLIC",
        "unibio.integration.identity.mode=pulse"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({PulseLoginJdbcStore.class, CredentialLoginAttemptJdbcAdapter.class, PulseCredentialLoginService.class,
        PulseCredentialLoginServiceTests.Configuration.class})
class PulseCredentialLoginServiceTests {
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final String REF = "a".repeat(43), BINDING = "b".repeat(64);
    @Autowired PulseCredentialLoginService service;
    @Autowired PulseLoginStore store;
    @Autowired JdbcTemplate db;
    @Autowired SessionMemory sessions;
    @BeforeEach void clear() {
        db.update("DELETE FROM pulse_login_attempts"); db.update("DELETE FROM pulse_binding_owners");
        db.update("DELETE FROM credential_login_locks"); sessions.values.clear();
    }
    @Test void encryptsContinuationAndBindsOnlyVerifiedIdentityWithIdempotentReceipt() {
        var first = service.login(REF, BINDING, "fixture", "fixture-password");
        assertThat(first.status()).isEqualTo(Status.CHALLENGE_REQUIRED);
        assertThat(sessions.values).isEmpty();
        byte[] cipher = db.queryForObject("SELECT encrypted_context FROM pulse_login_attempts", byte[].class);
        assertThat(new String(cipher, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("fixture-cookie", "fixture-password", REF);
        var auth = new PulseCredentialLoginService(store, new FixtureFlow()).completeMfa(REF, BINDING, "123456");
        assertThat(auth.authenticated()).isTrue(); assertThat(auth.verifiedMockMfa()).isFalse();
        assertThat(sessions.values).isEmpty();
        var cmd = new Bind(auth.pendingReference(), hash(REF), BINDING, ISSUER, "fixture-id", UUID.randomUUID(), 1);
        var receipt = service.bind(cmd);
        assertThat(service.bind(cmd)).isEqualTo(receipt);
        assertThat(sessions.findByUserId(cmd.userId()).orElseThrow().credentials()).containsEntry("__pulse_user_id", "fixture-id");
        assertThatThrownBy(() -> service.bind(new Bind(cmd.pendingReference(), cmd.attemptHash(), cmd.browserBindingHash(),
                cmd.issuer(), "another", cmd.userId(), 1))).isInstanceOf(UniversityIdentityException.class);
    }
    @Test void rejectsOtherBrowserAndFiveFailedCodesExhaustBudget() {
        service.login(REF, BINDING, "fixture", "fixture-password");
        assertThatThrownBy(() -> service.completeMfa(REF, "c".repeat(64), "123456")).isInstanceOf(UniversityIdentityException.class);
        for (int i = 0; i < 5; i++) assertThat(service.completeMfa(REF, BINDING, "000000").status())
                .isEqualTo(i == 4 ? Status.FAILED : Status.CHALLENGE_REQUIRED);
        assertThatThrownBy(() -> service.completeMfa(REF, BINDING, "123456")).isInstanceOf(UniversityIdentityException.class);
        assertThat(sessions.values).isEmpty();
    }
    @Test void rateLimitsAccountWithoutStoringLoginOrPassword() {
        for (int i = 0; i < 5; i++) service.login(((char)('a' + i) + "x".repeat(42)), BINDING, "fixture", "fixture-password");
        assertThatThrownBy(() -> service.login("z".repeat(43), BINDING, "FIXTURE", "fixture-password")).isInstanceOf(UniversityIdentityException.class);
        assertThat(db.queryForList("SELECT attempt_hash, browser_hash, account_hash FROM pulse_login_attempts").toString())
                .doesNotContain(REF, "fixture", "fixture-password");
    }
    @Test void leaseAllowsOnlyOneMfaConsumer() throws Exception {
        service.login(REF, BINDING, "fixture", "fixture-password");
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var tasks = java.util.List.<java.util.concurrent.Callable<Boolean>>of(() -> claim(), () -> claim());
            var results = pool.invokeAll(tasks);
            assertThat(results.get(0).get() ^ results.get(1).get()).isTrue();
        }
    }
    private boolean claim() { try { store.claim(hash(REF), BINDING); return true; } catch (UniversityIdentityException rejected) { return false; } }
    @Test void expiredChallengeCannotResume() {
        service.login(REF, BINDING, "fixture", "fixture-password");
        db.update("UPDATE pulse_login_attempts SET expires_at = ?", java.sql.Timestamp.from(NOW));
        assertThatThrownBy(() -> service.completeMfa(REF, BINDING, "123456")).isInstanceOf(UniversityIdentityException.class);
    }
    static class FixtureFlow implements PulseLoginFlow {
        @Override public Result login(String name, String password) { return new Result(Status.CHALLENGE_REQUIRED, Map.of("jar", "fixture-cookie"), ""); }
        @Override public Result complete(Map<String,String> continuation, String code) {
            if (!code.equals("123456")) return login("", "");
            return new Result(Status.AUTHENTICATED, Map.of("__pulse_cookie_jar", "fixture-cookie", "__pulse_expires", NOW.plusSeconds(3600).toString()), "fixture-id");
        }
    }
    static class SessionMemory implements ExternalSessionRepository {
        final Map<UUID, ExternalSession> values = new ConcurrentHashMap<>();
        public Optional<ExternalSession> findByUserId(UUID id) { return Optional.ofNullable(values.get(id)); }
        public ExternalSession save(ExternalSession value) { values.put(value.userId(), value); return value; }
    }
    @TestConfiguration static class Configuration {
        @Bean Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
        @Bean AesGcmSessionCipher cipher() { var props = new SessionCryptoProperties(); props.setKey(java.util.Base64.getEncoder().encodeToString(new byte[32])); return new AesGcmSessionCipher(props); }
        @Bean PulseLoginFlow flow() { return new FixtureFlow(); }
        @Bean SessionMemory sessions() { return new SessionMemory(); }
    }
}
