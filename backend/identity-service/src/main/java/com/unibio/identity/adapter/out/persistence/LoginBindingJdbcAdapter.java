package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.application.exception.ExternalAuthenticationException;
import com.unibio.identity.application.port.out.LoginBindingRepository;
import com.unibio.identity.application.port.out.TokenHashPort;
import com.unibio.identity.application.port.out.UniversityIdentityPort.Bind;
import com.unibio.identity.domain.model.ExternalAccountLink;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class LoginBindingJdbcAdapter implements LoginBindingRepository {
    private final JdbcTemplate db;
    private final EntityManager entityManager;
    private final TokenHashPort hashes;

    @Override
    public long reserve(String issuer, String subject) {
        String key = key(issuer, subject);
        db.update("""
                INSERT INTO identity.login_generations (tuple_hash, issued, activated)
                VALUES (?, 0, 0) ON CONFLICT DO NOTHING
                """, key);
        db.update("UPDATE identity.login_generations SET issued = issued + 1 WHERE tuple_hash = ?", key);
        return db.queryForObject("SELECT issued FROM identity.login_generations WHERE tuple_hash = ?", Long.class, key);
    }

    @Override
    public void save(Pending pending) {
        entityManager.flush();
        var cmd = pending.command();
        db.update("""
                INSERT INTO identity.pending_login_bindings (attempt_hash, pending_reference, issuer, external_subject,
                    user_id, generation, bind_until, mfa_verified_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, cmd.attemptHash(), cmd.pendingReference(), cmd.issuer(), cmd.subject(),
                cmd.userId(), cmd.generation(), Timestamp.from(pending.bindUntil()),
                pending.mfaVerifiedAt() == null ? null : Timestamp.from(pending.mfaVerifiedAt()));
    }

    @Override
    public Optional<Pending> find(String attemptHash, String browserHash) {
        return db.query("""
                SELECT p.* FROM identity.pending_login_bindings p
                JOIN identity.login_attempts a ON a.state_hash = p.attempt_hash
                WHERE p.attempt_hash = ? AND a.browser_binding_hash = ?
                """, (rs, row) -> {
            Timestamp mfa = rs.getTimestamp("mfa_verified_at");
            return new Pending(new Bind(rs.getObject("pending_reference", UUID.class), attemptHash,
                    browserHash, rs.getString("issuer"), rs.getString("external_subject"),
                    rs.getObject("user_id", UUID.class), rs.getLong("generation")),
                    rs.getTimestamp("bind_until").toInstant(), mfa == null ? null : mfa.toInstant());
        }, attemptHash, browserHash).stream().findFirst();
    }

    @Override
    public void claimResume(String attemptHash) {
        if (db.update("""
                UPDATE identity.pending_login_bindings SET resume_count = resume_count + 1
                WHERE attempt_hash = ? AND resume_count < 5
                """, attemptHash) != 1) throw new ExternalAuthenticationException();
    }

    @Override
    public void activate(Bind command) {
        // Ответ от более раннего входа не может перезаписать новую сессию.
        int updated = db.update("""
                UPDATE identity.login_generations SET activated = ?
                WHERE tuple_hash = ? AND issued = ? AND activated < ?
                """, command.generation(), key(command.issuer(), command.subject()),
                command.generation(), command.generation());
        if (updated != 1) throw new ExternalAuthenticationException();
    }

    @Override
    public void finish(Bind command, String tokenHash, UUID receiptId) {
        entityManager.flush();
        int updated = db.update("""
                UPDATE identity.local_sessions SET bind_receipt = ?, bind_generation = ?
                WHERE token_hash = ? AND user_id = ? AND bind_receipt IS NULL
                """, receiptId, command.generation(), tokenHash, command.userId());
        if (updated != 1 || db.update("DELETE FROM identity.pending_login_bindings WHERE attempt_hash = ?",
                command.attemptHash()) != 1) throw new ExternalAuthenticationException();
    }

    @Override
    public boolean current(String tokenHash, ExternalAccountLink link) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM identity.local_sessions s
                  LEFT JOIN identity.login_generations g ON g.tuple_hash = ?
                  WHERE s.token_hash = ? AND s.user_id = ? AND s.revoked_at IS NULL
                    AND ((s.bind_receipt IS NULL AND g.issued IS NULL)
                      OR (s.bind_receipt IS NOT NULL AND s.bind_generation = g.activated AND g.activated = g.issued)))
                """, Boolean.class, key(link.issuer(), link.externalSubject()), tokenHash, link.userId()));
    }

    private String key(String issuer, String subject) {
        return hashes.hash(("urn:unibio:provider:pulse".equals(issuer) ? "PULSE:" : "MOCK:") + issuer.length() + ":" + issuer + subject);
    }
}
