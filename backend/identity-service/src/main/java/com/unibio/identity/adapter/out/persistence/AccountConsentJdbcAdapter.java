package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.application.port.out.AccountConsentRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class AccountConsentJdbcAdapter implements AccountConsentRepository {
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    private final java.time.Clock clock;

    @Override
    public void record(String attemptHash, String version, String documentHash, Instant acceptedAt, Instant expiresAt) {
        entityManager.flush();
        jdbc.update("""
                INSERT INTO identity.account_consents
                (attempt_hash, document_version, document_hash, purpose, accepted_at, expires_at, evidence_reference)
                VALUES (?, ?, ?, 'ACCOUNT_ACCESS', ?, ?, ?)
                """, attemptHash, version, documentHash, Timestamp.from(acceptedAt), Timestamp.from(expiresAt),
                UUID.randomUUID().toString());
    }

    @Override
    public void bind(String attemptHash, UUID userId) {
        entityManager.flush();
        lockUser(userId);
        if (jdbc.update("""
                UPDATE identity.account_consents SET user_id = ?
                WHERE attempt_hash = ? AND user_id IS NULL AND expires_at > ? AND revoked_at IS NULL
                AND NOT EXISTS (SELECT 1 FROM identity.account_consent_revocations r
                    WHERE r.user_id = ? AND r.revoked_at >= identity.account_consents.accepted_at)
                """, userId, attemptHash, Timestamp.from(clock.instant()), userId) != 1) {
            throw new com.unibio.identity.application.exception.ExternalAuthenticationException();
        }
    }
    private void lockUser(UUID userId) {
        if (jdbc.queryForList("SELECT id FROM identity.users WHERE id = ? FOR UPDATE", UUID.class, userId).isEmpty()) {
            throw new com.unibio.identity.application.exception.ExternalAuthenticationException();
        }
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void revoke(UUID userId) {
        entityManager.flush();
        lockUser(userId);
        var now = Timestamp.from(clock.instant());
        jdbc.update("INSERT INTO identity.account_consent_revocations (user_id, revoked_at) VALUES (?, ?) ON CONFLICT DO NOTHING", userId, now);
        jdbc.update("UPDATE identity.account_consent_revocations SET revoked_at = GREATEST(revoked_at, ?) WHERE user_id = ?", now, userId);
        jdbc.update("UPDATE identity.account_consents SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL", now, userId);
        jdbc.update("UPDATE identity.local_sessions SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL", now, userId);
        jdbc.update("DELETE FROM identity.pending_login_bindings WHERE user_id = ?", userId);
    }

}
