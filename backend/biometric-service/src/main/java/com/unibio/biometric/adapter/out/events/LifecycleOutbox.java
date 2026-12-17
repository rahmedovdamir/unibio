package com.unibio.biometric.adapter.out.events;

import com.unibio.biometric.application.port.BiometricLifecycleEvents;
import com.unibio.biometric.application.port.OutboxRecoveryPort;
import com.unibio.biometric.application.port.BiometricRevocationLedger;
import com.unibio.biometric.application.port.BiometricRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public class LifecycleOutbox implements BiometricLifecycleEvents, OutboxRecoveryPort {
    private static final int MAX_ATTEMPTS = 5;
    private static final int LEASE_SECONDS = 30;
    private final JdbcTemplate db;
    private final boolean enabled;
    private final BiometricRevocationLedger ledger;
    private final BiometricRepository biometrics;

    public LifecycleOutbox(JdbcTemplate db, BiometricRevocationLedger ledger, BiometricRepository biometrics,
                           @Value("${biometric.kafka-enabled:false}") boolean enabled) {
        this.db = db;
        this.enabled = enabled;
        this.ledger = ledger;
        this.biometrics = biometrics;
    }

    @Override public boolean enabled() { return enabled; }

    @Transactional(propagation = Propagation.MANDATORY)
    @Override public void append(UUID profileId, Type type, Instant now) {
        append(profileId, type, null, now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    @Override public void enrollmentRequested(UUID profileId, UUID jobId, Instant now) {
        append(profileId, Type.ENROLLMENT_REQUESTED, jobId, now);
    }

    private void append(UUID profileId, Type type, UUID jobId, Instant now) {
        if (!enabled) return;
        // Вызывается под блокировкой профиля и участвует в той же транзакции.
        db.update("UPDATE biometric.profiles SET lifecycle_event_version = lifecycle_event_version + 1 WHERE id = ?", profileId);
        long version = db.queryForObject("SELECT lifecycle_event_version FROM biometric.profiles WHERE id = ?", Long.class, profileId);
        db.update("""
                INSERT INTO biometric.lifecycle_outbox (id, profile_id, aggregate_version, event_type, occurred_at, available_at, job_id, state)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING')
                """, UUID.randomUUID(), profileId, version, type.name(), Timestamp.from(now), Timestamp.from(now), jobId);
    }

    record Candidate(LifecycleEvent event, int attempts) {}

    // Снимок ограничен, чтобы метрики не сканировали всю очередь при каждом scrape.
    long sampleCount(String state, Instant dueBefore) {
        return db.queryForObject("""
                SELECT COUNT(*) FROM (SELECT id FROM biometric.lifecycle_outbox
                    WHERE state = ? AND available_at <= ? ORDER BY available_at, id LIMIT 10001) x
                """, Long.class, state, Timestamp.from(dueBefore));
    }

    List<Candidate> due(Instant now) {
        // Более новая версия профиля не обгоняет незавершённую отправку старой.
        return db.query("""
                SELECT o.* FROM biometric.lifecycle_outbox o WHERE o.state IN ('PENDING','LEASED')
                AND o.available_at <= ? AND NOT EXISTS (
                    SELECT 1 FROM biometric.lifecycle_outbox p WHERE p.profile_id = o.profile_id
                    AND p.aggregate_version < o.aggregate_version AND p.state IN ('PENDING','LEASED'))
                ORDER BY o.available_at, o.id LIMIT 16
                """, (rs, row) -> new Candidate(new LifecycleEvent(rs.getObject("id", UUID.class),
                Type.valueOf(rs.getString("event_type")), 1, "biometric-service", rs.getObject("profile_id", UUID.class),
                rs.getLong("aggregate_version"), rs.getTimestamp("occurred_at").toInstant(), rs.getObject("job_id", UUID.class)),
                rs.getInt("attempts")),
                Timestamp.from(now));
    }

    UUID claim(Candidate candidate, Instant now) {
        if (candidate.attempts() >= MAX_ATTEMPTS) {
            db.update("""
                    UPDATE biometric.lifecycle_outbox SET state = 'DEAD', claim_id = NULL
                    WHERE id = ? AND state = 'LEASED' AND attempts = ? AND available_at <= ?
                    """, candidate.event().eventId(), candidate.attempts(), Timestamp.from(now));
            return null;
        }
        var claimId = UUID.randomUUID();
        int updated = db.update("""
                UPDATE biometric.lifecycle_outbox SET state = 'LEASED', attempts = attempts + 1, claim_id = ?, available_at = ?
                WHERE id = ? AND attempts = ? AND state IN ('PENDING','LEASED') AND available_at <= ?
                """, claimId, Timestamp.from(now.plusSeconds(LEASE_SECONDS)), candidate.event().eventId(),
                candidate.attempts(), Timestamp.from(now));
        return updated == 1 ? claimId : null;
    }

    void markPublished(Candidate candidate, UUID claimId, Instant now) {
        db.update("""
                UPDATE biometric.lifecycle_outbox SET state = 'SENT', available_at = ?, claim_id = NULL
                WHERE id = ? AND state = 'LEASED' AND claim_id = ?
                """, Timestamp.from(now), candidate.event().eventId(), claimId);
    }

    boolean retry(Candidate candidate, UUID claimId, Instant now) {
        return db.update("""
                UPDATE biometric.lifecycle_outbox SET state = ?, available_at = ?, claim_id = NULL
                WHERE id = ? AND state = 'LEASED' AND claim_id = ?
                """, candidate.attempts() + 1 >= MAX_ATTEMPTS ? "DEAD" : "PENDING",
                Timestamp.from(now.plusSeconds(2L << candidate.attempts())), candidate.event().eventId(), claimId) == 1
                && candidate.attempts() + 1 >= MAX_ATTEMPTS;
    }

    @Override @Transactional
    public boolean redrive(UUID eventId, UUID operator, Instant now) {
        if (!enabled) return false;
        ledger.requireReady();
        var profile = db.queryForList("""
                SELECT profile_id FROM biometric.lifecycle_outbox WHERE id = ?
                """, UUID.class, eventId).stream().findFirst().orElse(null);
        if (profile == null) return false;
        var current = biometrics.lockExistingProfile(profile);
        var eventType = db.queryForObject("SELECT event_type FROM biometric.lifecycle_outbox WHERE id = ?", String.class, eventId);
        boolean consistent = switch (Type.valueOf(eventType)) {
            case ACTIVATED, RENEWED -> "ACTIVE".equals(current.state()) && current.activeVersionId() != null
                    && biometrics.latestConsent(current.subjectId()).filter(consent -> consent.validAt(now))
                    .filter(consent -> {
                        var template = biometrics.template(current.activeVersionId());
                        return "ACTIVE".equals(template.state()) && "MOCK".equals(template.source())
                                && template.consentId().equals(consent.id()) && now.isBefore(template.expiresAt());
                    }).isPresent();
            case DELETED -> "NOT_REGISTERED".equals(current.state());
            case REVOKED -> "REVOKED".equals(current.state());
            case ENROLLMENT_REQUESTED -> current.activeVersionId() == null && current.pendingEnrollmentId() == null;
        };
        if (!consistent) return false;
        // Не переигрываем старое событие после более новой версии. Тот же id сохранит inbox dedup.
        int updated = db.update("""
                UPDATE biometric.lifecycle_outbox o SET state = 'PENDING', attempts = 0,
                    available_at = ?, redrive_count = redrive_count + 1
                WHERE o.id = ? AND o.profile_id = ? AND o.state = 'DEAD' AND o.claim_id IS NULL AND o.redrive_count = 0
                    AND o.aggregate_version = (SELECT p.lifecycle_event_version FROM biometric.profiles p WHERE p.id = o.profile_id)
                    AND (o.job_id IS NULL OR EXISTS (SELECT 1 FROM biometric.enrollment_jobs j
                        JOIN biometric.profiles p ON p.id = j.profile_id
                        JOIN biometric.consents c ON c.id = (SELECT x.id FROM biometric.consents x
                             WHERE x.subject_id = p.subject_id ORDER BY x.granted_at DESC LIMIT 1)
                        WHERE j.id = o.job_id AND j.profile_id = o.profile_id AND j.state = 'WAITING_EVENT'
                            AND NOT p.batch_blocked AND j.expires_at > ?
                            AND c.id = j.consent_id AND c.expires_at > ? AND c.revoked_at IS NULL))
                """, Timestamp.from(now), eventId, profile, Timestamp.from(now), Timestamp.from(now));
        if (updated != 1) return false;
        db.update("""
                INSERT INTO biometric.audit (id, subject_id, event, resource_id, created_at)
                VALUES (?, ?, 'OUTBOX_EVENT_REDRIVEN', ?, ?)
                """, UUID.randomUUID(), operator, eventId, Timestamp.from(now));
        return true;
    }

    @Transactional
    public void receive(LifecycleEvent event, Instant now) {
        int inserted = db.update("""
                INSERT INTO biometric.lifecycle_inbox (event_id, profile_id, aggregate_version, event_type, processed_at)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, event.eventId(), event.aggregateId(), event.aggregateVersion(), event.eventType().name(), Timestamp.from(now));
        if (inserted == 1 && event.eventType() == Type.ENROLLMENT_REQUESTED) {
            db.update("""
                    UPDATE biometric.enrollment_jobs SET state = 'QUEUED', available_at = ?
                    WHERE id = ? AND profile_id = ? AND state = 'WAITING_EVENT' AND expires_at > ?
                    """, Timestamp.from(now), event.jobId(), event.aggregateId(), Timestamp.from(now));
        }
    }
}
