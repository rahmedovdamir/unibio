package com.unibio.biometric.adapter.out.persistence;

import com.unibio.biometric.application.port.EnrollmentJobStore;
import com.unibio.biometric.application.port.BiometricLifecycleEvents;
import com.unibio.biometric.application.port.BiometricRevocationLedger;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.biometric.domain.Template;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.unibio.biometric.domain.BiometricException.Code.*;

@Repository
@RequiredArgsConstructor
class JdbcEnrollmentJobStore implements EnrollmentJobStore {
    private static final String SOURCE_REVISION = "synthetic-fixed-v1";
    private static final int CAPACITY = 50_000;
    private static final int MAX_ATTEMPTS = 5;
    private final JdbcTemplate db;
    private final JdbcBiometricRepository profiles;
    private final Clock clock;
    private final BiometricLifecycleEvents events;
    private final BiometricRevocationLedger ledger;

    @Override @Transactional
    public Summary enqueue(UUID owner, String key, String digest, List<UUID> subjects, String model, String policy,
                           String documentHash, Instant now) {
        ledger.requireReady();
        db.queryForObject("SELECT id FROM biometric.batch_gate WHERE id = 1 FOR UPDATE", Integer.class);
        var existing = db.query("""
                SELECT id, request_digest FROM biometric.enrollment_batches WHERE owner_id = ? AND request_key = ?
                """, (rs, row) -> new BatchKey(rs.getObject("id", UUID.class), rs.getString("request_digest")), owner, key);
        if (!existing.isEmpty()) {
            var prior = existing.getFirst();
            if (!prior.digest().equals(digest)) throw new BiometricException(IDEMPOTENCY_CONFLICT);
            return status(owner, prior.id()).orElseThrow();
        }
        long outstanding = db.queryForObject("""
                SELECT COUNT(*) FROM biometric.enrollment_jobs
                WHERE state IN ('WAITING_EVENT','QUEUED','RUNNING','RETRY_WAIT','COMPLETED') AND expires_at > ?
                """, Long.class, ts(now));
        if (outstanding + subjects.size() > CAPACITY) throw new BiometricException(RATE_LIMITED);
        var batchId = UUID.randomUUID();
        db.update("""
                INSERT INTO biometric.enrollment_batches (id, owner_id, request_key, request_digest, requested_count, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, batchId, owner, key, digest, subjects.size(), ts(now));
        var args = new ArrayList<Object>(subjects);
        args.add(policy);
        args.add(documentHash);
        args.add(ts(now));
        List<ProfileConsent> targets = db.query("""
                SELECT p.id AS profile_id, c.id AS consent_id FROM biometric.profiles p
                JOIN biometric.consents c ON c.id = (SELECT x.id FROM biometric.consents x
                    WHERE x.subject_id = p.subject_id ORDER BY x.granted_at DESC LIMIT 1)
                WHERE p.subject_id IN (
                """ + placeholders(subjects.size()) + """
                ) AND p.state IN ('NOT_REGISTERED','NEEDS_REENROLLMENT') AND p.active_version_id IS NULL
                AND p.pending_enrollment_id IS NULL AND NOT p.batch_blocked
                AND c.policy_version = ? AND c.document_hash = ? AND c.revoked_at IS NULL AND c.expires_at > ?
                """, (rs, row) -> new ProfileConsent(rs.getObject("profile_id", UUID.class), rs.getObject("consent_id", UUID.class)),
                args.toArray());
        if (!targets.isEmpty()) {
            db.batchUpdate("""
                    INSERT INTO biometric.enrollment_jobs (id, batch_id, profile_id, consent_id, model_version,
                        source_version, state, available_at, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, targets.stream().map(t -> new Object[]{UUID.randomUUID(), batchId, t.profileId(), t.consentId(), model,
                    SOURCE_REVISION, events.enabled() ? "WAITING_EVENT" : "QUEUED", ts(now), ts(now.plusSeconds(86400))}).toList());
            if (events.enabled()) {
                var inserted = db.query("SELECT id, profile_id FROM biometric.enrollment_jobs WHERE batch_id = ? ORDER BY profile_id",
                        (rs, row) -> new Command(rs.getObject("id", UUID.class), rs.getObject("profile_id", UUID.class)), batchId);
                for (var command : inserted) events.enrollmentRequested(command.profileId(), command.id(), now);
            }
        }
        return status(owner, batchId).orElseThrow();
    }

    @Override
    public Optional<Summary> status(UUID owner, UUID id) {
        var requested = db.queryForList("""
                SELECT requested_count FROM biometric.enrollment_batches WHERE id = ? AND owner_id = ?
                """, Integer.class, id, owner).stream().findFirst();
        if (requested.isEmpty()) return Optional.empty();
        var counts = new LinkedHashMap<String, Integer>();
        db.query("SELECT state, COUNT(*) AS jobs FROM biometric.enrollment_jobs WHERE batch_id = ? GROUP BY state",
                rs -> { counts.put(rs.getString("state"), rs.getInt("jobs")); }, id);
        return Optional.of(new Summary(id, requested.get(), counts));
    }

    @Override @Transactional
    public List<Job> claim(int limit, Instant now) {
        ledger.requireReady();
        List<Job> jobs = db.query("""
                SELECT id, profile_id, consent_id, model_version, attempts FROM biometric.enrollment_jobs
                WHERE state IN ('QUEUED','RETRY_WAIT','RUNNING') AND available_at <= ? AND expires_at > ? AND attempts < ?
                ORDER BY available_at, id LIMIT ? FOR UPDATE SKIP LOCKED
                """, (rs, row) -> new Job(rs.getObject("id", UUID.class), rs.getObject("profile_id", UUID.class),
                rs.getObject("consent_id", UUID.class), rs.getString("model_version"), UUID.randomUUID(), rs.getInt("attempts") + 1),
                ts(now), ts(now), MAX_ATTEMPTS, limit);
        if (!jobs.isEmpty()) {
            db.batchUpdate("""
                    UPDATE biometric.enrollment_jobs SET state = 'RUNNING', attempts = ?, claim_id = ?, available_at = ?
                    WHERE id = ?
                    """, jobs.stream().map(j -> new Object[]{j.attempts(), j.claimId(), ts(now.plusSeconds(30)), j.id()}).toList());
        }
        return jobs;
    }

    @Override
    public UUID eligibleSubject(Job job, String policy, String documentHash, Instant now) {
        ledger.requireReady();
        return db.queryForList("""
                SELECT p.subject_id FROM biometric.profiles p JOIN biometric.enrollment_jobs j ON j.profile_id = p.id
                JOIN biometric.consents c ON c.id = (SELECT x.id FROM biometric.consents x
                    WHERE x.subject_id = p.subject_id ORDER BY x.granted_at DESC LIMIT 1)
                WHERE j.id = ? AND j.state = 'RUNNING' AND j.claim_id = ? AND j.available_at > ? AND j.expires_at > ?
                AND p.state IN ('NOT_REGISTERED','NEEDS_REENROLLMENT') AND NOT p.batch_blocked
                AND p.active_version_id IS NULL AND p.pending_enrollment_id IS NULL
                AND c.id = j.consent_id AND c.policy_version = ? AND c.document_hash = ?
                AND c.revoked_at IS NULL AND c.expires_at > ?
                """, UUID.class, job.id(), job.claimId(), ts(now), ts(now), policy, documentHash, ts(now))
                .stream().findFirst().orElse(null);
    }

    @Override @Transactional
    public boolean stage(Job job, Template template, String policy, String documentHash) {
        // Один порядок для revoke и adoption: профиль → job → ciphertext.
        profiles.lockExistingProfile(job.profileId());
        var held = db.queryForList("""
                SELECT id FROM biometric.enrollment_jobs WHERE id = ? AND claim_id = ? AND state = 'RUNNING' FOR UPDATE
                """, UUID.class, job.id(), job.claimId());
        Instant lockedAt = clock.instant();
        UUID owner = held.isEmpty() ? null : eligibleSubject(job, policy, documentHash, lockedAt);
        if (owner == null || !lockedAt.isBefore(template.expiresAt())) return false;
        var consent = profiles.latestConsent(owner).orElseThrow();
        Instant expires = consent.expiresAt().isBefore(template.expiresAt()) ? consent.expiresAt() : template.expiresAt();
        var staged = new Template(template.id(), template.profileId(), template.consentId(), template.modelVersion(),
                template.padModelVersion(), template.dimension(), template.source(), template.material(), template.state(), expires);
        profiles.insertCandidate(staged, lockedAt);
        db.update("""
                UPDATE biometric.enrollment_jobs SET state = 'COMPLETED', claim_id = NULL, candidate_id = ?, expires_at = ?
                WHERE id = ?
                """, staged.id(), ts(staged.expiresAt()), job.id());
        return true;
    }

    @Override
    public void fail(Job job, String requested, Instant now) {
        String state = "RETRY_WAIT".equals(requested) && job.attempts() >= MAX_ATTEMPTS ? "FAILED" : requested;
        db.update("""
                UPDATE biometric.enrollment_jobs SET state = ?, claim_id = NULL, available_at = ?
                WHERE id = ? AND claim_id = ? AND state = 'RUNNING' AND available_at > ?
                """, state, ts(now.plusSeconds(2L << (job.attempts() - 1))), job.id(), job.claimId(), ts(now));
    }

    @Override @Transactional
    public boolean redrive(UUID owner, UUID batchId, UUID jobId, String policy, String documentHash) {
        ledger.requireReady();
        db.queryForObject("SELECT id FROM biometric.batch_gate WHERE id = 1 FOR UPDATE", Integer.class);
        var profile = db.queryForList("""
                SELECT j.profile_id FROM biometric.enrollment_jobs j
                JOIN biometric.enrollment_batches b ON b.id = j.batch_id
                WHERE b.owner_id = ? AND b.id = ? AND j.id = ?
                """, UUID.class, owner, batchId, jobId).stream().findFirst().orElse(null);
        if (profile == null) return false;
        profiles.lockExistingProfile(profile);
        Instant now = clock.instant();
        long outstanding = db.queryForObject("""
                SELECT COUNT(*) FROM biometric.enrollment_jobs
                WHERE state IN ('WAITING_EVENT','QUEUED','RUNNING','RETRY_WAIT','COMPLETED') AND expires_at > ?
                """, Long.class, ts(now));
        if (outstanding >= CAPACITY) throw new BiometricException(RATE_LIMITED);
        int updated = db.update("""
                UPDATE biometric.enrollment_jobs j
                SET state = 'QUEUED', attempts = 0, available_at = ?, redrive_count = redrive_count + 1
                WHERE j.id = ? AND j.profile_id = ? AND j.state = 'FAILED' AND j.redrive_count = 0
                    AND j.candidate_id IS NULL AND j.claim_id IS NULL AND j.expires_at > ?
                    AND j.source_version = ? AND j.model_version = 'synthetic-fixture-v1'
                    AND EXISTS (SELECT 1 FROM biometric.profiles p
                        JOIN biometric.consents c ON c.id = (SELECT x.id FROM biometric.consents x
                            WHERE x.subject_id = p.subject_id ORDER BY x.granted_at DESC LIMIT 1)
                        WHERE p.id = j.profile_id AND p.state IN ('NOT_REGISTERED','NEEDS_REENROLLMENT')
                            AND NOT p.batch_blocked AND p.active_version_id IS NULL AND p.pending_enrollment_id IS NULL
                            AND c.id = j.consent_id AND c.policy_version = ? AND c.document_hash = ?
                            AND c.revoked_at IS NULL AND c.expires_at > ?)
                """, ts(now), jobId, profile, ts(now), SOURCE_REVISION, policy, documentHash, ts(now));
        if (updated != 1) return false;
        profiles.audit(owner, "BATCH_JOB_REDRIVEN", jobId, now);
        return true;
    }

    @Override
    public Optional<Staged> candidate(UUID profileId, UUID consentId, Instant now) {
        var rows = db.query("""
                SELECT id, candidate_id FROM biometric.enrollment_jobs WHERE profile_id = ? AND consent_id = ?
                AND state = 'COMPLETED' AND expires_at > ? ORDER BY expires_at DESC, id LIMIT 1 FOR UPDATE
                """, (rs, row) -> new Candidate(rs.getObject("id", UUID.class), rs.getObject("candidate_id", UUID.class)),
                profileId, consentId, ts(now));
        if (rows.isEmpty()) return Optional.empty();
        var row = rows.getFirst();
        var template = profiles.template(row.templateId());
        if (!"PENDING_CONFIRMATION".equals(template.state()) || template.material().wrappedDek() == null) return Optional.empty();
        return Optional.of(new Staged(row.jobId(), template));
    }

    @Override
    public void adopted(UUID jobId) {
        if (db.update("UPDATE biometric.enrollment_jobs SET state = 'ADOPTED' WHERE id = ? AND state = 'COMPLETED'", jobId) != 1) {
            throw new IllegalStateException("Prepared candidate is no longer available");
        }
    }

    @Override @Transactional
    public int purge(Instant now) {
        var rows = db.query("""
                SELECT id, candidate_id FROM biometric.enrollment_jobs
                WHERE (state IN ('WAITING_EVENT','QUEUED','RETRY_WAIT','RUNNING','COMPLETED') AND expires_at <= ?)
                OR (state = 'RUNNING' AND attempts >= ? AND available_at <= ?)
                ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED
                """, (rs, row) -> new Candidate(rs.getObject("id", UUID.class), rs.getObject("candidate_id", UUID.class)),
                ts(now), MAX_ATTEMPTS, ts(now));
        if (rows.isEmpty()) return 0;
        var templates = rows.stream().map(Candidate::templateId).filter(java.util.Objects::nonNull).toArray();
        if (templates.length > 0) db.update("""
                UPDATE biometric.template_versions SET state = 'EXPIRED', ciphertext = NULL, wrapped_dek = NULL, nonce = NULL
                WHERE id IN (
                """ + placeholders(templates.length) + ")", templates);
        db.update("UPDATE biometric.enrollment_jobs SET state = 'EXPIRED', claim_id = NULL WHERE id IN ("
                + placeholders(rows.size()) + ")", rows.stream().map(Candidate::jobId).toArray());
        return rows.size();
    }

    @Override
    public void block(UUID profileId) {
        db.update("UPDATE biometric.profiles SET batch_blocked = TRUE WHERE id = ?", profileId);
        db.update("""
                UPDATE biometric.enrollment_jobs SET state = 'CANCELLED', claim_id = NULL
                WHERE profile_id = ? AND state IN ('WAITING_EVENT','QUEUED','RUNNING','RETRY_WAIT','COMPLETED')
                """, profileId);
    }

    @Override
    public void allow(UUID profileId) {
        db.update("UPDATE biometric.profiles SET batch_blocked = FALSE WHERE id = ?", profileId);
    }

    private static String placeholders(int n) { return String.join(",", Collections.nCopies(n, "?")); }
    private static Timestamp ts(Instant value) { return Timestamp.from(value); }

    private record Command(UUID id, UUID profileId) {}
    private record BatchKey(UUID id, String digest) {}
    private record ProfileConsent(UUID profileId, UUID consentId) {}
    private record Candidate(UUID jobId, UUID templateId) {}
}
