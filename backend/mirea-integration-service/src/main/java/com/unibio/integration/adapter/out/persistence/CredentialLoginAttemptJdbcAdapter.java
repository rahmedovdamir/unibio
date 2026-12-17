package com.unibio.integration.adapter.out.persistence;

import com.unibio.integration.application.port.out.CredentialLoginAttemptRepository;
import com.unibio.integration.domain.model.CredentialLoginAttempt;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class CredentialLoginAttemptJdbcAdapter implements CredentialLoginAttemptRepository {
    private final JdbcTemplate jdbc;

    @Override
    public Optional<CredentialLoginAttempt> findForUpdate(String hash) {
        return jdbc.query("SELECT * FROM credential_login_attempts WHERE reference_hash = ? FOR UPDATE",
                (rs, row) -> new CredentialLoginAttempt(
                        rs.getString("reference_hash"), rs.getString("browser_binding_hash"),
                        rs.getString("account_hash"), rs.getString("mock_tuple_hash"), rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("expires_at").toInstant(), rs.getInt("failures"),
                        rs.getBoolean("consumed")), hash).stream().findFirst();
    }

    @Override
    public void lockAccount(String hash) {
        for (int attempt = 0; attempt < 3; attempt++) {
            jdbc.update("INSERT INTO credential_login_locks (account_hash) VALUES (?) ON CONFLICT DO NOTHING", hash);
            // UPDATE удерживает строку до завершения login; retry нужен, если cleaner успел удалить старый lock.
            if (jdbc.update("UPDATE credential_login_locks SET touched_at = CURRENT_TIMESTAMP WHERE account_hash = ?", hash) == 1) return;
        }
        throw new IllegalStateException("Credential account lock unavailable");
    }

    @Override
    public long countRecent(String accountHash, Instant since) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM credential_login_attempts
                WHERE account_hash = ? AND created_at >= ?
                """, Long.class, accountHash, Timestamp.from(since));
    }

    @Override
    public void insert(CredentialLoginAttempt attempt) {
        jdbc.update("""
                INSERT INTO credential_login_attempts
                (reference_hash, browser_binding_hash, account_hash, mock_tuple_hash, created_at, expires_at, failures, consumed)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, attempt.referenceHash(), attempt.browserBindingHash(), attempt.accountHash(), attempt.mockTupleHash(),
                Timestamp.from(attempt.createdAt()), Timestamp.from(attempt.expiresAt()),
                attempt.failures(), attempt.consumed());
    }

    @Override
    public void finish(String hash, int failures, boolean consumed) {
        jdbc.update("""
                UPDATE credential_login_attempts SET failures = ?, consumed = ?
                WHERE reference_hash = ?
                """, failures, consumed, hash);
    }
}
