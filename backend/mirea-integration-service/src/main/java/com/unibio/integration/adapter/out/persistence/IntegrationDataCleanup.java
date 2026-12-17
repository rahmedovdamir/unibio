package com.unibio.integration.adapter.out.persistence;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;

@Component
@RequiredArgsConstructor
public class IntegrationDataCleanup {
    private final JdbcTemplate db;

    @Transactional
    public void run(Instant now) {
        db.update("""
                DELETE FROM credential_login_attempts WHERE reference_hash IN (
                    SELECT reference_hash FROM credential_login_attempts WHERE expires_at <= ? AND created_at <= ?
                    ORDER BY expires_at, reference_hash LIMIT 100 FOR UPDATE SKIP LOCKED)
                """, Timestamp.from(now), Timestamp.from(now.minusSeconds(60)));
        db.update("""
                DELETE FROM credential_login_locks WHERE account_hash IN (
                    SELECT l.account_hash FROM credential_login_locks l WHERE l.touched_at <= ?
                    AND NOT EXISTS (SELECT 1 FROM credential_login_attempts a WHERE a.account_hash = l.account_hash)
                    AND NOT EXISTS (SELECT 1 FROM pulse_login_attempts p WHERE p.account_hash = l.account_hash)
                    ORDER BY l.touched_at, l.account_hash LIMIT 100 FOR UPDATE SKIP LOCKED)
                """, Timestamp.from(now.minusSeconds(86400)));
        db.update("""
                DELETE FROM external_sessions WHERE user_id IN (
                    SELECT user_id FROM external_sessions WHERE expires_at <= ?
                    ORDER BY expires_at, user_id LIMIT 100 FOR UPDATE SKIP LOCKED)
                """, Timestamp.from(now));

        db.update("""
                DELETE FROM mock_login_bindings WHERE reference_hash IN (
                    SELECT reference_hash FROM mock_login_bindings
                    WHERE (receipt_id IS NULL AND bind_until <= ?) OR session_expires_at <= ?
                    ORDER BY bind_until, reference_hash LIMIT 100 FOR UPDATE SKIP LOCKED)
                """, Timestamp.from(now), Timestamp.from(now));

        db.update("""
                DELETE FROM pulse_login_attempts WHERE attempt_hash IN (
                    SELECT attempt_hash FROM pulse_login_attempts WHERE expires_at <= ?
                    ORDER BY expires_at, attempt_hash LIMIT 100 FOR UPDATE SKIP LOCKED)
                """, Timestamp.from(now));

        // Операция и receipt остаются доказательством сверки и блокируют повторную внешнюю запись.
        db.update("""
                UPDATE upstream_operations SET result_message = NULL WHERE attempt_id IN (
                    SELECT attempt_id FROM upstream_operations WHERE result_message IS NOT NULL AND updated_at <= ?
                    ORDER BY updated_at, attempt_id LIMIT 100 FOR UPDATE SKIP LOCKED)
                """, Timestamp.from(now.minusSeconds(7 * 86400L)));
    }
}
