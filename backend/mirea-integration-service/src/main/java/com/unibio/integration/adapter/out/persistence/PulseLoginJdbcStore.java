package com.unibio.integration.adapter.out.persistence;

import com.unibio.integration.application.port.in.CredentialLoginUseCase.Bind;
import com.unibio.integration.application.port.in.CredentialLoginUseCase.Receipt;
import com.unibio.integration.application.port.out.CredentialLoginAttemptRepository;
import com.unibio.integration.application.port.out.ExternalSessionRepository;
import com.unibio.integration.application.port.out.PulseLoginFlow;
import com.unibio.integration.application.port.out.PulseLoginStore;
import com.unibio.integration.application.port.out.SessionCipher;
import com.unibio.integration.application.service.PulseCredentialLoginService;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import com.unibio.integration.domain.model.ExternalSession;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import static com.unibio.integration.application.port.in.CredentialLoginUseCase.Status;
import static com.unibio.integration.application.service.PulseCredentialLoginService.hash;

@Repository
@RequiredArgsConstructor
public class PulseLoginJdbcStore implements PulseLoginStore {
    private final JdbcTemplate db;
    private final SessionCipher cipher;
    private final CredentialLoginAttemptRepository accounts;
    private final ExternalSessionRepository sessions;
    private final Clock clock;

    @Override @Transactional public Claim begin(String attempt, String binding, String account) {
        accounts.lockAccount(account);
        Instant now = clock.instant();
        if (db.queryForObject("SELECT COUNT(*) FROM pulse_login_attempts WHERE account_hash = ? AND created_at >= ?",
                Long.class, account, Timestamp.from(now.minusSeconds(60))) >= 5) throw new UniversityIdentityException();
        UUID contextId = UUID.randomUUID(), lease = UUID.randomUUID();
        Instant until = now.plusSeconds(300).truncatedTo(ChronoUnit.SECONDS);
        db.update("""
                INSERT INTO pulse_login_attempts (attempt_hash, browser_hash, account_hash, context_id,
                encrypted_context, key_ref, state, created_at, expires_at, lease_id, lease_until)
                VALUES (?, ?, ?, ?, ?, ?, 'BUSY', ?, ?, ?, ?)
                """, attempt, binding, account, contextId, cipher.encrypt(contextId, Map.of()), cipher.keyRef(),
                Timestamp.from(now), Timestamp.from(until), lease, Timestamp.from(now.plusSeconds(30)));
        return new Claim(attempt, binding, contextId, lease, until, 0, Map.of());
    }
    @Override @Transactional public Claim claim(String attempt, String binding) {
        var row = byAttempt(attempt);
        if (!row.binding().equals(binding) || !row.state().equals("CHALLENGE_REQUIRED")
                || !clock.instant().isBefore(row.until()) || row.failures() >= 5) throw new UniversityIdentityException();
        UUID lease = UUID.randomUUID();
        db.update("UPDATE pulse_login_attempts SET state = 'BUSY', lease_id = ?, lease_until = ? WHERE attempt_hash = ?",
                lease, Timestamp.from(clock.instant().plusSeconds(30)), attempt);
        return new Claim(attempt, binding, row.contextId(), lease, row.until(), row.failures(), context(row));
    }
    @Override @Transactional public Completion finish(Claim claim, PulseLoginFlow.Result result) {
        Row row = byAttempt(claim.attempt());
        Instant now = clock.instant();
        if (!row.state().equals("BUSY") || !claim.lease().equals(row.lease()) || !now.isBefore(row.until())
                || !now.isBefore(row.leaseUntil()) || !row.binding().equals(claim.binding())) throw new UniversityIdentityException();
        int failures = row.failures() + (!claim.context().isEmpty() && result.status() == Status.CHALLENGE_REQUIRED ? 1 : 0);
        Status status = failures >= 5 ? Status.FAILED : result.status();
        UUID reference = status == Status.AUTHENTICATED ? UUID.randomUUID() : null;
        var payload = new LinkedHashMap<String, String>();
        if (status == Status.AUTHENTICATED || status == Status.CHALLENGE_REQUIRED) payload.putAll(result.context());
        payload.put("attempt", claim.attempt()); payload.put("browser", claim.binding()); payload.put("source", "PULSE");
        if (reference != null) {
            if (result.subject() == null || result.subject().isBlank() || result.subject().length() > 512
                    || !payload.containsKey("__pulse_cookie_jar")) throw new UniversityIdentityException();
            Instant expiry = Instant.parse(payload.get("__pulse_expires"));
            if (!now.isBefore(expiry) || expiry.isAfter(now.plusSeconds(8 * 3600))) throw new UniversityIdentityException();
            payload.put("subject", result.subject()); payload.put("issuer", PulseCredentialLoginService.ISSUER);
        }
        db.update("""
                UPDATE pulse_login_attempts SET state = ?, encrypted_context = ?, failures = ?, pending_hash = ?,
                lease_id = NULL, lease_until = NULL WHERE attempt_hash = ?
                """, status.name(), cipher.encrypt(row.contextId(), payload), failures,
                reference == null ? null : hash(reference.toString()), claim.attempt());
        return new Completion(status, reference);
    }
    @Override @Transactional public Receipt bind(Bind cmd) {
        if (cmd.pendingReference() == null || cmd.userId() == null || cmd.generation() <= 0
                || !PulseCredentialLoginService.ISSUER.equals(cmd.issuer()) || cmd.subject() == null
                || cmd.attemptHash() == null || !cmd.attemptHash().matches("[0-9a-f]{64}")
                || cmd.browserBindingHash() == null || !cmd.browserBindingHash().matches("[0-9a-f]{64}")) throw new UniversityIdentityException();
        Row row = byAttempt(cmd.attemptHash());
        if (!hash(cmd.pendingReference().toString()).equals(row.pendingHash()) || !row.binding().equals(cmd.browserBindingHash())
                || !clock.instant().isBefore(row.until()) || !java.util.Set.of("AUTHENTICATED", "BOUND").contains(row.state())) throw new UniversityIdentityException();
        var payload = context(row);
        if (!cmd.issuer().equals(payload.get("issuer")) || !cmd.subject().equals(payload.get("subject"))
                || !cmd.attemptHash().equals(payload.get("attempt")) || !cmd.browserBindingHash().equals(payload.get("browser"))
                || !"PULSE".equals(payload.get("source"))) throw new UniversityIdentityException();
        Instant expires = Instant.parse(payload.get("__pulse_expires"));
        if (!clock.instant().isBefore(expires)) throw new UniversityIdentityException();
        String tuple = hash(cmd.issuer().length() + ":" + cmd.issuer() + cmd.subject());
        db.update("INSERT INTO pulse_binding_owners (tuple_hash, user_id, last_generation) VALUES (?, ?, 0) ON CONFLICT DO NOTHING", tuple, cmd.userId());
        long latest = db.query("SELECT last_generation FROM pulse_binding_owners WHERE tuple_hash = ? AND user_id = ? FOR UPDATE",
                (rs, n) -> rs.getLong(1), tuple, cmd.userId()).stream().findFirst().orElseThrow(UniversityIdentityException::new);
        if (row.receipt() != null) {
            if (!cmd.userId().equals(row.userId()) || cmd.generation() != row.generation() || latest != row.generation()) throw new UniversityIdentityException();
            return new Receipt(row.receipt(), cmd.userId(), latest, cmd.pendingReference(), expires);
        }
        if (latest >= cmd.generation()) throw new UniversityIdentityException();
        var credentials = new LinkedHashMap<String, String>(payload);
        credentials.keySet().removeAll(java.util.Set.of("attempt", "browser", "source", "issuer", "subject"));
        credentials.put("__pulse_user_id", cmd.subject());
        credentials.put("__pulse_generation", Long.toString(cmd.generation()));
        sessions.save(new ExternalSession(cmd.userId(), expires, credentials));
        UUID receipt = UUID.randomUUID();
        db.update("UPDATE pulse_binding_owners SET last_generation = ? WHERE tuple_hash = ?", cmd.generation(), tuple);
        db.update("UPDATE pulse_login_attempts SET state = 'BOUND', user_id = ?, generation = ?, receipt_id = ?, session_expires_at = ? WHERE attempt_hash = ?",
                cmd.userId(), cmd.generation(), receipt, Timestamp.from(expires), cmd.attemptHash());
        return new Receipt(receipt, cmd.userId(), cmd.generation(), cmd.pendingReference(), expires);
    }
    private Map<String, String> context(Row row) {
        if (!cipher.keyRef().equals(row.keyRef())) throw new UniversityIdentityException();
        return cipher.decrypt(row.contextId(), row.ciphertext());
    }
    private Row byAttempt(String hash) {
        return db.query("SELECT * FROM pulse_login_attempts WHERE attempt_hash = ? FOR UPDATE", (rs, n) -> row(rs), hash)
                .stream().findFirst().orElseThrow(UniversityIdentityException::new);
    }
    private static Row row(ResultSet rs) throws SQLException {
        var leaseUntil = rs.getTimestamp("lease_until");
        return new Row(rs.getString("browser_hash"), rs.getObject("context_id", UUID.class), rs.getBytes("encrypted_context"),
                rs.getString("key_ref"), rs.getString("state"), rs.getTimestamp("expires_at").toInstant(),
                rs.getObject("lease_id", UUID.class), leaseUntil == null ? null : leaseUntil.toInstant(), rs.getInt("failures"),
                rs.getString("pending_hash"), rs.getObject("user_id", UUID.class), rs.getLong("generation"), rs.getObject("receipt_id", UUID.class));
    }
    private record Row(String binding, UUID contextId, byte[] ciphertext, String keyRef, String state, Instant until,
                       UUID lease, Instant leaseUntil, int failures, String pendingHash, UUID userId, long generation, UUID receipt) {
        @Override public String toString() { return "PulseRow[REDACTED]"; }
    }
}
