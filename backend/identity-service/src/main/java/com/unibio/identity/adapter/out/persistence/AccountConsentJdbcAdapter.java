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
        jdbc.update("UPDATE identity.account_consents SET user_id = ? WHERE attempt_hash = ?", userId, attemptHash);
    }
}
