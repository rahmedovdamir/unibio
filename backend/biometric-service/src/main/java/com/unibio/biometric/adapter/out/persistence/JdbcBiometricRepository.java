package com.unibio.biometric.adapter.out.persistence;

import com.unibio.biometric.application.port.BiometricRepository;
import com.unibio.biometric.domain.Consent;
import com.unibio.biometric.domain.Enrollment;
import com.unibio.biometric.domain.Profile;
import com.unibio.biometric.domain.Template;
import com.unibio.biometric.domain.Template.ProtectedTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcBiometricRepository implements BiometricRepository {
    private final JdbcTemplate jdbc;

    @Override public Profile lockProfile(UUID subjectId) {
        jdbc.update("INSERT INTO biometric.profiles (id, subject_id, state) VALUES (?, ?, 'NOT_REGISTERED') ON CONFLICT DO NOTHING",
                UUID.randomUUID(), subjectId);
        return jdbc.queryForObject("SELECT * FROM biometric.profiles WHERE subject_id = ? FOR UPDATE",
                (rs, row) -> new Profile(uuid(rs, "id"), uuid(rs, "subject_id"), rs.getString("state"),
                        uuid(rs, "active_version_id"), uuid(rs, "pending_enrollment_id"), instant(rs, "pending_expires_at")), subjectId);
    }

    @Override public Optional<Consent> latestConsent(UUID subjectId) {
        return jdbc.query("SELECT * FROM biometric.consents WHERE subject_id = ? ORDER BY granted_at DESC LIMIT 1",
                (rs, row) -> new Consent(uuid(rs, "id"), uuid(rs, "subject_id"), rs.getString("policy_version"),
                        rs.getString("document_hash"), rs.getString("evidence_reference"), instant(rs, "granted_at"),
                        instant(rs, "expires_at"), instant(rs, "revoked_at")), subjectId).stream().findFirst();
    }

    @Override public void insertConsent(Consent consent) {
        jdbc.update("""
                INSERT INTO biometric.consents (id, subject_id, purpose, policy_version, document_hash,
                evidence_reference, granted_at, expires_at) VALUES (?, ?, 'attendance.verification', ?, ?, ?, ?, ?)
                """, consent.id(), consent.subjectId(), consent.policyVersion(), consent.documentHash(),
                consent.evidenceReference(), timestamp(consent.grantedAt()), timestamp(consent.expiresAt()));
    }

    @Override public boolean revokeConsent(UUID subjectId, UUID consentId, Instant now) {
        return jdbc.update("UPDATE biometric.consents SET revoked_at = COALESCE(revoked_at, ?) WHERE id = ? AND subject_id = ?",
                timestamp(now), consentId, subjectId) == 1;
    }

    @Override public Optional<Enrollment> findByKey(UUID profileId, String key) {
        return jdbc.query("SELECT * FROM biometric.enrollments WHERE profile_id = ? AND idempotency_key = ?",
                (rs, row) -> enrollment(rs), profileId, key).stream().findFirst();
    }

    @Override public Optional<Enrollment> findEnrollment(UUID profileId, UUID id) {
        return jdbc.query("SELECT * FROM biometric.enrollments WHERE profile_id = ? AND id = ?",
                (rs, row) -> enrollment(rs), profileId, id).stream().findFirst();
    }

    @Override public long recentEnrollmentRequests(UUID profileId, Instant since) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM biometric.audit WHERE resource_id = ? AND event = 'ENROLLMENT_REQUESTED' AND created_at >= ?",
                Long.class, profileId, timestamp(since));
    }

    @Override public Template template(UUID id) {
        return jdbc.queryForObject("SELECT * FROM biometric.template_versions WHERE id = ?", (rs, row) ->
                new Template(uuid(rs, "id"), uuid(rs, "profile_id"), uuid(rs, "consent_id"), rs.getString("model_version"),
                        rs.getString("pad_model_version"), rs.getInt("dimension"), rs.getString("source"),
                        new ProtectedTemplate(rs.getBytes("ciphertext"), rs.getBytes("wrapped_dek"),
                                rs.getBytes("nonce"), rs.getString("key_version")), rs.getString("state"),
                        instant(rs, "expires_at")), id);
    }

    @Override public void start(Profile profile, Enrollment enrollment, Template template, Instant now) {
        var material = template.material();
        jdbc.update("""
                INSERT INTO biometric.template_versions (id, profile_id, consent_id, model_version, pad_model_version,
                dimension, source, ciphertext, wrapped_dek, nonce, key_version, state, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING_CONFIRMATION', ?, ?)
                """, template.id(), profile.id(), template.consentId(), template.modelVersion(), template.padModelVersion(), template.dimension(),
                template.source(), material.ciphertext(), material.wrappedDek(), material.nonce(), material.keyVersion(),
                timestamp(now), timestamp(template.expiresAt()));
        jdbc.update("""
                INSERT INTO biometric.enrollments (id, profile_id, consent_id, session_binding, idempotency_key, challenge_hash,
                version_id, state, created_at, expires_at, failures) VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING_CONFIRMATION', ?, ?, 0)
                """, enrollment.id(), profile.id(), enrollment.consentId(), enrollment.sessionBinding(), enrollment.idempotencyKey(),
                enrollment.challengeHash(), enrollment.versionId(), timestamp(now), timestamp(enrollment.expiresAt()));
        jdbc.update("""
                UPDATE biometric.profiles SET state = 'PENDING_CONFIRMATION', pending_enrollment_id = ?,
                pending_expires_at = ? WHERE id = ?
                """, enrollment.id(), timestamp(enrollment.expiresAt()), profile.id());
    }

    @Override public void reject(Enrollment enrollment, int failures, boolean terminal) {
        jdbc.update("UPDATE biometric.enrollments SET failures = ?, state = ? WHERE id = ?",
                failures, terminal ? "FAILED" : "PENDING_CONFIRMATION", enrollment.id());
        if (terminal) {
            eraseTemplate(enrollment.versionId(), "FAILED");
            jdbc.update("UPDATE biometric.profiles SET state = 'NOT_REGISTERED', pending_enrollment_id = NULL, pending_expires_at = NULL WHERE id = ?",
                    enrollment.profileId());
        }
    }

    @Override public void activate(Profile profile, Enrollment enrollment, Instant expiresAt) {
        jdbc.update("UPDATE biometric.template_versions SET state = 'ACTIVE', expires_at = ? WHERE id = ?",
                timestamp(expiresAt), enrollment.versionId());
        jdbc.update("UPDATE biometric.enrollments SET state = 'ACTIVE', challenge_hash = NULL WHERE id = ?", enrollment.id());
        jdbc.update("UPDATE biometric.profiles SET state = 'ACTIVE', active_version_id = ?, pending_enrollment_id = NULL, pending_expires_at = NULL WHERE id = ?",
                enrollment.versionId(), profile.id());
    }

    @Override public void clear(Profile profile, String state, String enrollmentState) {
        cancelVerifications(profile.id());
        jdbc.update("UPDATE biometric.template_versions SET ciphertext = NULL, wrapped_dek = NULL, nonce = NULL, state = ? WHERE profile_id = ?",
                state, profile.id());
        jdbc.update("UPDATE biometric.enrollments SET state = ?, challenge_hash = NULL WHERE profile_id = ? AND state IN ('PENDING_CONFIRMATION', 'ACTIVE')",
                enrollmentState, profile.id());
        jdbc.update("UPDATE biometric.profiles SET state = ?, active_version_id = NULL, pending_enrollment_id = NULL, pending_expires_at = NULL WHERE id = ?",
                state.equals("EXPIRED") ? "NOT_REGISTERED" : state, profile.id());
    }

    @Override public int expirePending(Instant now) {
        var profiles = jdbc.query("""
                SELECT p.id, p.subject_id FROM biometric.profiles p WHERE pending_expires_at <= ? OR EXISTS
                (SELECT 1 FROM biometric.template_versions t WHERE t.id = p.active_version_id AND t.expires_at <= ?)
                ORDER BY id LIMIT 100 FOR UPDATE
                """,
                (rs, row) -> new ProfileKey(uuid(rs, "id"), uuid(rs, "subject_id")), timestamp(now), timestamp(now));
        var ids = profiles.stream().map(ProfileKey::id).toList();
        if (ids.isEmpty()) return 0;
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        jdbc.update("UPDATE biometric.template_versions SET ciphertext = NULL, wrapped_dek = NULL, nonce = NULL, state = 'EXPIRED' WHERE profile_id IN (" + placeholders + ")", ids.toArray());
        jdbc.update("UPDATE biometric.enrollments SET state = 'EXPIRED', challenge_hash = NULL WHERE state IN ('PENDING_CONFIRMATION', 'ACTIVE') AND profile_id IN (" + placeholders + ")", ids.toArray());
        jdbc.update("UPDATE biometric.verifications SET state = 'CANCELLED', challenge_hash = NULL, grant_hash = NULL WHERE state IN ('WAITING_CAPTURE', 'VERIFIED') AND profile_id IN (" + placeholders + ")", ids.toArray());
        jdbc.update("UPDATE biometric.profiles SET state = 'NOT_REGISTERED', active_version_id = NULL, pending_enrollment_id = NULL, pending_expires_at = NULL WHERE id IN (" + placeholders + ")", ids.toArray());
        jdbc.batchUpdate("INSERT INTO biometric.audit (id, subject_id, event, resource_id, created_at) VALUES (?, ?, ?, ?, ?)",
                profiles.stream().map(profile -> new Object[]{UUID.randomUUID(), profile.subjectId(), "PROFILE_EXPIRED",
                        profile.id(), timestamp(now)}).toList());
        return ids.size();
    }

    @Override public void audit(UUID subjectId, String event, UUID resourceId, Instant now) {
        jdbc.update("INSERT INTO biometric.audit (id, subject_id, event, resource_id, created_at) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), subjectId, event, resourceId, timestamp(now));
    }

    private record ProfileKey(UUID id, UUID subjectId) {}

    private void cancelVerifications(UUID profileId) {
        jdbc.update("UPDATE biometric.verifications SET state = 'CANCELLED', challenge_hash = NULL, grant_hash = NULL WHERE profile_id = ? AND state IN ('WAITING_CAPTURE', 'VERIFIED')", profileId);
    }

    private void eraseTemplate(UUID id, String state) {
        jdbc.update("UPDATE biometric.template_versions SET ciphertext = NULL, wrapped_dek = NULL, nonce = NULL, state = ? WHERE id = ?", state, id);
    }
    private static Enrollment enrollment(ResultSet rs) throws SQLException {
        return new Enrollment(uuid(rs, "id"), uuid(rs, "profile_id"), uuid(rs, "consent_id"), rs.getString("session_binding"),
                rs.getString("idempotency_key"), rs.getString("challenge_hash"), uuid(rs, "version_id"),
                rs.getString("state"), instant(rs, "expires_at"), rs.getInt("failures"));
    }
    private static UUID uuid(ResultSet rs, String name) throws SQLException { return rs.getObject(name, UUID.class); }
    private static Instant instant(ResultSet rs, String name) throws SQLException {
        Timestamp value = rs.getTimestamp(name);
        return value == null ? null : value.toInstant();
    }
    private static Timestamp timestamp(Instant value) { return Timestamp.from(value); }
}
