package com.unibio.attendance.adapter.out.persistence;

import com.unibio.attendance.application.port.AttemptRepository;
import com.unibio.attendance.application.port.UniversityAttendancePort;
import com.unibio.attendance.domain.Attempt;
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
public class JdbcAttemptRepository implements AttemptRepository {
    private final JdbcTemplate jdbc;
    @Override public void lockSubject(UUID subjectId) {
        jdbc.update("INSERT INTO attendance.subject_locks (subject_id) VALUES (?) ON CONFLICT DO NOTHING", subjectId);
        jdbc.queryForObject("SELECT subject_id FROM attendance.subject_locks WHERE subject_id = ? FOR UPDATE", UUID.class, subjectId);
    }
    @Override public Optional<Attempt> find(UUID subjectId, UUID id) {
        return jdbc.query("SELECT * FROM attendance.attempts WHERE subject_id = ? AND id = ?", (rs, row) -> attempt(rs), subjectId, id).stream().findFirst();
    }
    @Override public Optional<Attempt> findKey(UUID subjectId, String keyHash) {
        return jdbc.query("SELECT * FROM attendance.attempts WHERE subject_id = ? AND key_hash = ?", (rs, row) -> attempt(rs), subjectId, keyHash).stream().findFirst();
    }
    @Override public boolean unresolved(UUID subjectId, UUID exceptId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM attendance.attempts WHERE subject_id = ? AND id <> ? AND state IN ('AUTHORIZING', 'DISPATCHING', 'UNKNOWN')",
                Long.class, subjectId, exceptId) > 0;
    }
    @Override public long recent(UUID subjectId, Instant since) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM attendance.attempts WHERE subject_id = ? AND created_at >= ?", Long.class, subjectId, Timestamp.from(since));
    }
    @Override public void insert(Attempt a, Instant now) {
        jdbc.update("""
                INSERT INTO attendance.attempts (id, subject_id, session_binding, key_hash, operation_digest,
                qr_fingerprint, state, expires_at, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, 'WAITING_BIOMETRIC', ?, ?, ?)
                """, a.id(), a.subjectId(), a.sessionBinding(), a.keyHash(), a.operationDigest(), a.qrFingerprint(),
                Timestamp.from(a.expiresAt()), Timestamp.from(now), Timestamp.from(now));
    }
    @Override public void challenge(UUID id, UUID verificationId, Instant expiresAt) {
        jdbc.update("UPDATE attendance.attempts SET verification_id = ?, expires_at = ? WHERE id = ? AND state = 'WAITING_BIOMETRIC'",
                verificationId, Timestamp.from(expiresAt), id);
    }
    @Override public boolean transition(UUID id, String expected, String state, String code, Instant now) {
        return jdbc.update("UPDATE attendance.attempts SET state = ?, code = ?, updated_at = ? WHERE id = ? AND state = ?",
                state, code, Timestamp.from(now), id, expected) == 1;
    }
    @Override public void finish(UUID id, UniversityAttendancePort.Result result, Instant now) {
        jdbc.update("""
                UPDATE attendance.attempts SET state = ?, code = ?, receipt = ?, confirmed_at = ?, updated_at = ?
                WHERE id = ? AND state IN ('DISPATCHING', 'UNKNOWN')
                """, result.state(), result.code(), result.receipt(), "CONFIRMED".equals(result.state()) ? Timestamp.from(now) : null, Timestamp.from(now), id);
    }
    @Override public int recover(Instant now) {
        // Пакет ограничен: ни внешних вызовов, ни повторного dispatch.
        var ids = jdbc.query("""
                SELECT id FROM attendance.attempts WHERE (state = 'WAITING_BIOMETRIC' AND expires_at <= ?)
                OR (state IN ('AUTHORIZING', 'DISPATCHING') AND (expires_at <= ? OR updated_at <= ?))
                ORDER BY id LIMIT 100 FOR UPDATE
                """, (rs, row) -> rs.getObject("id", UUID.class), Timestamp.from(now), Timestamp.from(now), Timestamp.from(now.minusSeconds(15)));
        if (ids.isEmpty()) return 0;
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        return jdbc.update("""
                UPDATE attendance.attempts SET code = CASE state WHEN 'DISPATCHING' THEN 'DISPATCH_UNKNOWN'
                WHEN 'AUTHORIZING' THEN 'AUTHORIZATION_UNKNOWN' ELSE 'CHALLENGE_EXPIRED' END,
                state = CASE state WHEN 'DISPATCHING' THEN 'UNKNOWN' WHEN 'AUTHORIZING' THEN 'CANCELLED' ELSE 'EXPIRED' END
                WHERE id IN (
                """ + placeholders + ")", ids.toArray());
    }
    private static Attempt attempt(ResultSet rs) throws SQLException {
        var confirmed = rs.getTimestamp("confirmed_at");
        return new Attempt(rs.getObject("id", UUID.class), rs.getObject("subject_id", UUID.class), rs.getString("session_binding"),
                rs.getString("key_hash"), rs.getString("operation_digest"), rs.getString("qr_fingerprint"), rs.getString("state"),
                rs.getObject("verification_id", UUID.class), rs.getTimestamp("expires_at").toInstant(), rs.getString("code"),
                rs.getString("receipt"), confirmed == null ? null : confirmed.toInstant());
    }
}
