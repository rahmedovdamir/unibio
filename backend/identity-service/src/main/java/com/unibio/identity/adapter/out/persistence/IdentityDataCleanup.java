package com.unibio.identity.adapter.out.persistence;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Component
@RequiredArgsConstructor
public class IdentityDataCleanup {
    private static final String RETIRED_BROWSER = "0".repeat(64);
    private final JdbcTemplate db;

    @Transactional
    public void run(Instant now) {
        Timestamp current = Timestamp.from(now);
        Timestamp evidenceCutoff = Timestamp.from(now.minusSeconds(7 * 86400L));

        // Как при входе: сначала блокировка attempts, затем связанные согласия.
        var attempts = db.queryForList("""
                SELECT a.state_hash FROM identity.login_attempts a WHERE a.expires_at <= ?
                AND (a.browser_binding_hash <> ? OR NOT EXISTS (
                    SELECT 1 FROM identity.account_consents c WHERE c.attempt_hash = a.state_hash
                         AND c.user_id IS NOT NULL AND c.expires_at > ?
                         AND (c.revoked_at IS NULL OR c.revoked_at > ?)))
                ORDER BY a.expires_at, a.state_hash LIMIT 100 FOR UPDATE SKIP LOCKED
                """, String.class, current, RETIRED_BROWSER, evidenceCutoff, evidenceCutoff);
        if (!attempts.isEmpty()) {
            String selected = in(attempts);
            var arguments = new ArrayList<Object>(attempts);
            arguments.add(evidenceCutoff);
            arguments.add(evidenceCutoff);
            db.update("DELETE FROM identity.account_consents WHERE attempt_hash IN (" + selected
                    + ") AND (user_id IS NULL OR expires_at <= ? OR revoked_at <= ?)", arguments.toArray());
            db.update("""
                    DELETE FROM identity.login_attempts a WHERE state_hash IN (
                    """ + selected + ") AND NOT EXISTS (SELECT 1 FROM identity.account_consents c WHERE c.attempt_hash = a.state_hash)",
                    attempts.toArray());
            arguments.clear();
            arguments.add(RETIRED_BROWSER);
            arguments.add(current);
            arguments.addAll(attempts);
            db.update("""
                    UPDATE identity.login_attempts SET browser_binding_hash = ?, redirect_uri = 'urn:unibio:retired-login',
                    consumed_at = COALESCE(consumed_at, ?) WHERE state_hash IN (
                    """ + selected + ")", arguments.toArray());
        }
        var sessions = db.queryForList("""
                SELECT token_hash FROM identity.local_sessions WHERE expires_at <= ? OR revoked_at <= ?
                ORDER BY token_hash LIMIT 100 FOR UPDATE SKIP LOCKED
                """, String.class, current, Timestamp.from(now.minusSeconds(86400)));
        if (!sessions.isEmpty()) {
            db.update("DELETE FROM identity.local_sessions WHERE token_hash IN (" + in(sessions) + ")", sessions.toArray());
        }
    }

    private static String in(List<?> selected) {
        return String.join(",", Collections.nCopies(selected.size(), "?"));
    }
}
