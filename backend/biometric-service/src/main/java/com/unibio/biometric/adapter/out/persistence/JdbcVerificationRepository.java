package com.unibio.biometric.adapter.out.persistence;

import com.unibio.biometric.application.port.VerificationRepository;
import com.unibio.biometric.domain.Verification;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcVerificationRepository implements VerificationRepository {
    private final JdbcTemplate jdbc;

    @Override public Optional<Verification> find(UUID profileId, UUID id) {
        return jdbc.query("SELECT * FROM biometric.verifications WHERE profile_id = ? AND id = ?",
                (rs, row) -> verification(rs), profileId, id).stream().findFirst();
    }
    @Override public Optional<Verification> findOperation(UUID profileId, UUID operationId) {
        return jdbc.query("SELECT * FROM biometric.verifications WHERE profile_id = ? AND operation_id = ?",
                (rs, row) -> verification(rs), profileId, operationId).stream().findFirst();
    }
    @Override public long recentRequests(UUID profileId, Instant since) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM biometric.verifications WHERE profile_id = ? AND created_at >= ?",
                Long.class, profileId, Timestamp.from(since));
    }
    @Override public void insert(Verification v, Instant now) {
        jdbc.update("""
                INSERT INTO biometric.verifications (id, profile_id, consent_id, version_id, operation_id,
                operation_digest, session_binding, challenge_hash, state, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'WAITING_CAPTURE', ?, ?)
                """, v.id(), v.profileId(), v.consentId(), v.versionId(), v.operationId(), v.operationDigest(),
                v.sessionBinding(), v.challengeHash(), Timestamp.from(now), Timestamp.from(v.expiresAt()));
    }
    @Override public void rejected(UUID id, int failures) {
        jdbc.update("UPDATE biometric.verifications SET failures = ?, state = ?, challenge_hash = CASE WHEN ? = 5 THEN NULL ELSE challenge_hash END WHERE id = ?",
                failures, failures == 5 ? "REJECTED" : "WAITING_CAPTURE", failures, id);
    }
    @Override public void verified(UUID id, String grantHash, Instant expiresAt) {
        jdbc.update("UPDATE biometric.verifications SET state = 'VERIFIED', challenge_hash = NULL, grant_hash = ?, grant_expires_at = ? WHERE id = ?",
                grantHash, Timestamp.from(expiresAt), id);
    }
    @Override public void state(UUID id, String state) {
        jdbc.update("UPDATE biometric.verifications SET state = ?, challenge_hash = NULL, grant_hash = NULL WHERE id = ?", state, id);
    }
    @Override public void prepareDispatch(UUID id, Instant expiresAt) {
        jdbc.update("""
                UPDATE biometric.verifications SET state = 'DISPATCH_PENDING', challenge_hash = NULL,
                    grant_hash = NULL, grant_expires_at = ? WHERE id = ?
                """, Timestamp.from(expiresAt), id);
    }
    @Override public boolean authorizeDispatch(UUID id, Instant now) {
        return jdbc.update("""
                UPDATE biometric.verifications SET state = 'DISPATCH_AUTHORIZED', dispatch_authorized_at = ?
                WHERE id = ? AND state = 'DISPATCH_PENDING' AND grant_expires_at > ?
                """, Timestamp.from(now), id, Timestamp.from(now)) == 1;
    }
    @Override public int expire(Instant now) {
        // Сначала блокируется профиль: тот же порядок блокировок, что у capture/consume/revoke.
        var profiles = jdbc.query("""
                SELECT p.id FROM biometric.profiles p WHERE EXISTS
                (SELECT 1 FROM biometric.verifications v WHERE v.profile_id = p.id AND
                ((v.state = 'WAITING_CAPTURE' AND v.expires_at <= ?) OR (v.state IN ('VERIFIED', 'DISPATCH_PENDING') AND v.grant_expires_at <= ?)))
                ORDER BY p.id LIMIT 100 FOR UPDATE
                """, (rs, row) -> rs.getObject("id", UUID.class), Timestamp.from(now), Timestamp.from(now));
        if (profiles.isEmpty()) return 0;
        String placeholders = String.join(",", java.util.Collections.nCopies(profiles.size(), "?"));
        var args = new java.util.ArrayList<Object>(profiles);
        args.add(Timestamp.from(now)); args.add(Timestamp.from(now));
        return jdbc.update("UPDATE biometric.verifications SET state = 'EXPIRED', challenge_hash = NULL, grant_hash = NULL WHERE profile_id IN ("
                + placeholders + ") AND ((state = 'WAITING_CAPTURE' AND expires_at <= ?) OR (state IN ('VERIFIED', 'DISPATCH_PENDING') AND grant_expires_at <= ?))", args.toArray());
    }
    private static Verification verification(ResultSet rs) throws SQLException {
        var grantExpiry = rs.getTimestamp("grant_expires_at");
        return new Verification(rs.getObject("id", UUID.class), rs.getObject("profile_id", UUID.class),
                rs.getObject("consent_id", UUID.class), rs.getObject("version_id", UUID.class), rs.getObject("operation_id", UUID.class),
                rs.getString("operation_digest"), rs.getString("session_binding"), rs.getString("challenge_hash"),
                rs.getString("grant_hash"), rs.getString("state"), rs.getTimestamp("expires_at").toInstant(),
                grantExpiry == null ? null : grantExpiry.toInstant(), rs.getInt("failures"));
    }
}
