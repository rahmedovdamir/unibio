package com.unibio.biometric.adapter.out.persistence;

import com.unibio.biometric.application.port.BiometricRepository;
import com.unibio.biometric.application.port.BiometricRevocationLedger;
import org.springframework.transaction.annotation.Transactional;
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
    private final BiometricRevocationLedger ledger;

    @Override public Profile lockProfile(UUID subjectId) {
        ledger.requireReady();
        jdbc.update("INSERT INTO biometric.profiles (id, subject_id, state) VALUES (?, ?, 'NOT_REGISTERED') ON CONFLICT DO NOTHING",
                UUID.randomUUID(), subjectId);
        var locked = jdbc.queryForObject("SELECT * FROM biometric.profiles WHERE subject_id = ? FOR UPDATE",
                (rs, row) -> profile(rs), subjectId);
        ledger.requireReady();
        return applyLedger(locked);
    }

    @Override public Profile lockExistingProfile(UUID profileId) {
        ledger.requireReady();
        var locked = findLocked(profileId).orElseThrow();
        ledger.requireReady();
        return applyLedger(locked);
    }

    @Override @Transactional
    public void replayRevocations(UUID profileId) {
        findLocked(profileId).ifPresent(this::applyLedger);
    }

    @Override public void markRevocationApplied(BiometricRevocationLedger.Entry entry) {
        jdbc.update("""
                INSERT INTO biometric.revocation_replay_receipts (event_id, profile_id, applied_at)
                VALUES (?, ?, ?) ON CONFLICT DO NOTHING
                """, entry.id(), entry.profileId(), timestamp(entry.occurredAt()));
    }

    private Optional<Profile> findLocked(UUID profileId) {
        return jdbc.query("SELECT * FROM biometric.profiles WHERE id = ? FOR UPDATE",
                (rs, row) -> profile(rs), profileId).stream().findFirst();
    }

    private Profile applyLedger(Profile locked) {
        if (!ledger.enabled()) return locked;
        var entries = ledger.entries(locked.id());
        if (entries.isEmpty()) return locked;
        var applied = new java.util.HashSet<>(jdbc.queryForList(
                "SELECT event_id FROM biometric.revocation_replay_receipts WHERE profile_id = ?", UUID.class, locked.id()));
        var current = locked;
        for (var entry : entries) {
            if (!current.subjectId().equals(entry.subjectId())) throw new IllegalStateException("Revocation binding does not match");
            if (applied.contains(entry.id())) continue;
            if (entry.kind() == BiometricRevocationLedger.Kind.DELETE) {
                cancelBatchForReplay(current.id());
                clear(current, "NOT_REGISTERED", "CANCELLED");
            } else if (revokeConsent(current.subjectId(), entry.consentId(), entry.occurredAt())
                    && latestConsent(current.subjectId()).filter(value -> value.id().equals(entry.consentId())).isPresent()) {
                cancelBatchForReplay(current.id());
                clear(current, "REVOKED", "CANCELLED");
            }
            markRevocationApplied(entry);
            current = findLocked(current.id()).orElseThrow();
        }
        return current;
    }

    private void cancelBatchForReplay(UUID profileId) {
        // Порядок блокировок: профиль → задания → шифротекст.
        jdbc.update("UPDATE biometric.profiles SET batch_blocked = TRUE WHERE id = ?", profileId);
        jdbc.update("""
                UPDATE biometric.enrollment_jobs SET state = 'CANCELLED', claim_id = NULL
                WHERE profile_id = ? AND state IN ('WAITING_EVENT','QUEUED','RUNNING','RETRY_WAIT','COMPLETED')
                """, profileId);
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
        insertCandidate(template, now);
        writeEnrollment(profile, enrollment, now);
    }

    @Override public void adopt(Profile profile, Enrollment enrollment, Instant now) {
        jdbc.update("UPDATE biometric.template_versions SET expires_at = ? WHERE id = ? AND state = 'PENDING_CONFIRMATION'",
                timestamp(enrollment.expiresAt()), enrollment.versionId());
        writeEnrollment(profile, enrollment, now);
    }

    void insertCandidate(Template template, Instant now) {
        var material = template.material();
        jdbc.update("""
                INSERT INTO biometric.template_versions (id, profile_id, consent_id, model_version, pad_model_version,
                dimension, source, ciphertext, wrapped_dek, nonce, key_version, state, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING_CONFIRMATION', ?, ?)
                """, template.id(), template.profileId(), template.consentId(), template.modelVersion(), template.padModelVersion(), template.dimension(),
                template.source(), material.ciphertext(), material.wrappedDek(), material.nonce(), material.keyVersion(),
                timestamp(now), timestamp(template.expiresAt()));
    }

    private void writeEnrollment(Profile profile, Enrollment enrollment, Instant now) {
        jdbc.update("""
                INSERT INTO biometric.enrollments (id, profile_id, consent_id, session_binding, idempotency_key, challenge_hash,
                version_id, previous_version_id, state, created_at, expires_at, failures)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING_CONFIRMATION', ?, ?, 0)
                """, enrollment.id(), profile.id(), enrollment.consentId(), enrollment.sessionBinding(), enrollment.idempotencyKey(),
                enrollment.challengeHash(), enrollment.versionId(), enrollment.previousVersionId(), timestamp(now), timestamp(enrollment.expiresAt()));
        jdbc.update("""
                UPDATE biometric.profiles SET state = ?, pending_enrollment_id = ?,
                pending_expires_at = ? WHERE id = ?
                """, enrollment.renewal() ? "ACTIVE" : "PENDING_CONFIRMATION", enrollment.id(), timestamp(enrollment.expiresAt()), profile.id());
    }

    @Override public void reject(Enrollment enrollment, int failures, boolean terminal) {
        jdbc.update("UPDATE biometric.enrollments SET failures = ?, state = ? WHERE id = ?",
                failures, terminal ? "FAILED" : "PENDING_CONFIRMATION", enrollment.id());
        if (terminal) {
            eraseTemplate(enrollment.versionId(), "FAILED");
            jdbc.update("UPDATE biometric.enrollments SET challenge_hash = NULL WHERE id = ?", enrollment.id());
            clearPendingPointer(enrollment.profileId());
        }
    }

    @Override public void activate(Profile profile, Enrollment enrollment, Instant expiresAt) {
        if (enrollment.renewal()) {
            cancelVerifications(profile.id());
            eraseTemplate(enrollment.previousVersionId(), "SUPERSEDED");
            jdbc.update("UPDATE biometric.enrollments SET state = 'SUPERSEDED' WHERE profile_id = ? AND version_id = ? AND state = 'ACTIVE'",
                    profile.id(), enrollment.previousVersionId());
        }
        jdbc.update("UPDATE biometric.template_versions SET state = 'ACTIVE', expires_at = ? WHERE id = ?",
                timestamp(expiresAt), enrollment.versionId());
        jdbc.update("UPDATE biometric.enrollments SET state = 'ACTIVE', challenge_hash = NULL WHERE id = ?", enrollment.id());
        jdbc.update("UPDATE biometric.profiles SET state = 'ACTIVE', active_version_id = ?, pending_enrollment_id = NULL, pending_expires_at = NULL WHERE id = ?",
                enrollment.versionId(), profile.id());
    }

    @Override public void discardPending(Profile profile, String state) {
        jdbc.update("""
                UPDATE biometric.template_versions SET ciphertext = NULL, wrapped_dek = NULL, nonce = NULL, state = ?
                WHERE id = (SELECT version_id FROM biometric.enrollments WHERE id = ? AND state = 'PENDING_CONFIRMATION')
                """, state, profile.pendingEnrollmentId());
        jdbc.update("UPDATE biometric.enrollments SET state = ?, challenge_hash = NULL WHERE id = ? AND state = 'PENDING_CONFIRMATION'",
                state, profile.pendingEnrollmentId());
        clearPendingPointer(profile.id());
    }

    private void clearPendingPointer(UUID profileId) {
        jdbc.update("""
                UPDATE biometric.profiles SET state = CASE WHEN active_version_id IS NULL THEN 'NOT_REGISTERED' ELSE 'ACTIVE' END,
                pending_enrollment_id = NULL, pending_expires_at = NULL WHERE id = ?
                """, profileId);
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
        var locked = jdbc.query("""
                SELECT p.* FROM biometric.profiles p WHERE pending_expires_at <= ? OR EXISTS
                (SELECT 1 FROM biometric.template_versions t WHERE t.id = p.active_version_id AND t.expires_at <= ?)
                ORDER BY p.id LIMIT 100 FOR UPDATE
                """, (rs, row) -> profile(rs), timestamp(now), timestamp(now));
        var activeIds = locked.stream().map(Profile::activeVersionId).filter(java.util.Objects::nonNull).toList();
        // После ожидания блокировки старый snapshot мог бы принять активированный кандидат за просроченный.
        var expiredVersions = new java.util.HashSet<UUID>();
        if (!activeIds.isEmpty()) {
            String placeholders = String.join(",", Collections.nCopies(activeIds.size(), "?"));
            var arguments = new java.util.ArrayList<Object>(activeIds);
            arguments.add(timestamp(now));
            expiredVersions.addAll(jdbc.queryForList("SELECT id FROM biometric.template_versions WHERE id IN (" + placeholders
                    + ") AND expires_at <= ?", UUID.class, arguments.toArray()));
        }
        var profiles = locked.stream().filter(p -> expiredVersions.contains(p.activeVersionId())
                || p.pendingExpiresAt() != null && !p.pendingExpiresAt().isAfter(now)).toList();
        var renewalCandidates = profiles.stream()
                .filter(p -> p.activeVersionId() != null && !expiredVersions.contains(p.activeVersionId())).toList();
        // У renewal истечение challenge не должно стирать действующий эталон.
        if (!renewalCandidates.isEmpty()) {
            var pendingIds = renewalCandidates.stream().map(Profile::pendingEnrollmentId).toArray();
            String pendingPlaceholders = String.join(",", Collections.nCopies(pendingIds.length, "?"));
            jdbc.update("UPDATE biometric.template_versions SET ciphertext = NULL, wrapped_dek = NULL, nonce = NULL, state = 'EXPIRED' WHERE id IN (SELECT version_id FROM biometric.enrollments WHERE id IN (" + pendingPlaceholders + ") AND state = 'PENDING_CONFIRMATION')", pendingIds);
            jdbc.update("UPDATE biometric.enrollments SET state = 'EXPIRED', challenge_hash = NULL WHERE id IN (" + pendingPlaceholders + ") AND state = 'PENDING_CONFIRMATION'", pendingIds);
            jdbc.update("UPDATE biometric.profiles SET pending_enrollment_id = NULL, pending_expires_at = NULL WHERE id IN (" + pendingPlaceholders + ")",
                    renewalCandidates.stream().map(Profile::id).toArray());
            jdbc.batchUpdate("INSERT INTO biometric.audit (id, subject_id, event, resource_id, created_at) VALUES (?, ?, ?, ?, ?)",
                    renewalCandidates.stream().map(p -> new Object[]{UUID.randomUUID(), p.subjectId(), "RENEWAL_EXPIRED",
                            p.pendingEnrollmentId(), timestamp(now)}).toList());
        }
        var expiredProfiles = profiles.stream()
                .filter(p -> p.activeVersionId() == null || expiredVersions.contains(p.activeVersionId())).toList();
        var ids = expiredProfiles.stream().map(Profile::id).toList();
        if (ids.isEmpty()) return renewalCandidates.size();
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        jdbc.update("UPDATE biometric.template_versions SET ciphertext = NULL, wrapped_dek = NULL, nonce = NULL, state = 'EXPIRED' WHERE profile_id IN (" + placeholders + ")", ids.toArray());
        jdbc.update("UPDATE biometric.enrollments SET state = 'EXPIRED', challenge_hash = NULL WHERE state IN ('PENDING_CONFIRMATION', 'ACTIVE') AND profile_id IN (" + placeholders + ")", ids.toArray());
        jdbc.update("UPDATE biometric.verifications SET state = 'CANCELLED', challenge_hash = NULL, grant_hash = NULL WHERE state IN ('WAITING_CAPTURE', 'VERIFIED', 'DISPATCH_PENDING') AND profile_id IN (" + placeholders + ")", ids.toArray());
        jdbc.update("UPDATE biometric.profiles SET state = 'NOT_REGISTERED', active_version_id = NULL, pending_enrollment_id = NULL, pending_expires_at = NULL WHERE id IN (" + placeholders + ")", ids.toArray());
        jdbc.batchUpdate("INSERT INTO biometric.audit (id, subject_id, event, resource_id, created_at) VALUES (?, ?, ?, ?, ?)",
                expiredProfiles.stream().map(p -> new Object[]{UUID.randomUUID(), p.subjectId(), "PROFILE_EXPIRED",
                        p.id(), timestamp(now)}).toList());
        return profiles.size();
    }

    @Override public void audit(UUID subjectId, String event, UUID resourceId, Instant now) {
        jdbc.update("INSERT INTO biometric.audit (id, subject_id, event, resource_id, created_at) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), subjectId, event, resourceId, timestamp(now));
    }

    private static Profile profile(ResultSet rs) throws SQLException {
        return new Profile(uuid(rs, "id"), uuid(rs, "subject_id"), rs.getString("state"),
                uuid(rs, "active_version_id"), uuid(rs, "pending_enrollment_id"), instant(rs, "pending_expires_at"));
    }

    private void cancelVerifications(UUID profileId) {
        jdbc.update("UPDATE biometric.verifications SET state = 'CANCELLED', challenge_hash = NULL, grant_hash = NULL WHERE profile_id = ? AND state IN ('WAITING_CAPTURE', 'VERIFIED', 'DISPATCH_PENDING')", profileId);
    }

    private void eraseTemplate(UUID id, String state) {
        jdbc.update("UPDATE biometric.template_versions SET ciphertext = NULL, wrapped_dek = NULL, nonce = NULL, state = ? WHERE id = ?", state, id);
    }
    private static Enrollment enrollment(ResultSet rs) throws SQLException {
        return new Enrollment(uuid(rs, "id"), uuid(rs, "profile_id"), uuid(rs, "consent_id"), rs.getString("session_binding"),
                rs.getString("idempotency_key"), rs.getString("challenge_hash"), uuid(rs, "version_id"), uuid(rs, "previous_version_id"),
                rs.getString("state"), instant(rs, "expires_at"), rs.getInt("failures"));
    }
    private static UUID uuid(ResultSet rs, String name) throws SQLException { return rs.getObject(name, UUID.class); }
    private static Instant instant(ResultSet rs, String name) throws SQLException {
        Timestamp value = rs.getTimestamp(name);
        return value == null ? null : value.toInstant();
    }
    private static Timestamp timestamp(Instant value) { return Timestamp.from(value); }
}
