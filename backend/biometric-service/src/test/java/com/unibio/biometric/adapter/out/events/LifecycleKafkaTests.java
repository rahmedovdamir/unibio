package com.unibio.biometric.adapter.out.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.biometric.application.port.BiometricLifecycleEvents.Type;
import com.unibio.biometric.application.port.EnrollmentJobStore;
import java.sql.Timestamp;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "biometric.kafka-enabled=true", "biometric.outbox-delay=30000",
        "spring.datasource.url=jdbc:h2:mem:lifecycle-kafka;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@ActiveProfiles("test")
@DirtiesContext
@EmbeddedKafka(kraft = true, partitions = 1, topics = {LifecycleKafka.TOPIC, LifecycleKafka.ENROLLMENT, "biometric.lifecycle.dlq.v1", "biometric.enrollment.dlq.v1"},
        bootstrapServersProperty = "spring.kafka.bootstrap-servers")
class LifecycleKafkaTests {
    @Autowired LifecycleOutbox outbox;
    @Autowired EnrollmentJobStore jobs;
    @Autowired LifecycleKafka publisher;
    @Autowired LifecycleQueueMetrics queueMetrics;
    @Autowired io.micrometer.core.instrument.MeterRegistry metrics;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired TransactionTemplate tx;

    @Test void transactionBoundaryPublicationAndDuplicateDelivery() throws Exception {
        var profile = UUID.randomUUID();
        var now = Instant.now().minusSeconds(1);
        db.update("INSERT INTO biometric.profiles (id, subject_id, state) VALUES (?, ?, 'ACTIVE')", profile, UUID.randomUUID());
        tx.executeWithoutResult(transaction -> {
            outbox.append(profile, Type.ACTIVATED, now);
            transaction.setRollbackOnly();
        });
        assertThat(outbox.due(Instant.now())).isEmpty();

        tx.executeWithoutResult(transaction -> outbox.append(profile, Type.ACTIVATED, now));
        var event = outbox.due(Instant.now()).getFirst().event();
        assertThat(event.aggregateVersion()).isEqualTo(1);
        publisher.publish();
        waitUntil(() -> countInbox(event.eventId()) == 1);
        String payload = json.writeValueAsString(event);
        kafka.send(LifecycleKafka.TOPIC, profile.toString(), payload).get(5, TimeUnit.SECONDS);

        tx.executeWithoutResult(transaction -> outbox.append(profile, Type.RENEWED, now));
        var next = outbox.due(Instant.now()).getFirst().event();
        publisher.publish();
        waitUntil(() -> countInbox(next.eventId()) == 1);
        assertThat(next.aggregateVersion()).isEqualTo(2);
        // Потребление второй версии доказывает, что дубликат перед ней не остановил партицию.
        assertThat(countInbox(event.eventId())).isEqualTo(1);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.lifecycle_outbox WHERE state = 'SENT' AND profile_id = ?",
                Integer.class, profile)).isEqualTo(2);
    }

    @Test void batchCommandUnlocksTheDurableJobOnlyAfterInboxCommit() throws Exception {
        var owner = UUID.randomUUID();
        var profile = UUID.randomUUID();
        var subject = UUID.randomUUID();
        var now = Instant.now().minusSeconds(1);
        db.update("INSERT INTO biometric.profiles (id, subject_id, state) VALUES (?, ?, 'NOT_REGISTERED')", profile, subject);
        db.update("""
                INSERT INTO biometric.consents (id, subject_id, purpose, policy_version, document_hash,
                    evidence_reference, granted_at, expires_at) VALUES (?, ?, 'attendance.verification', 'mock', 'hash', 'fixture', ?, ?)
                """, UUID.randomUUID(), subject, Timestamp.from(now), Timestamp.from(now.plusSeconds(500)));
        var batch = jobs.enqueue(owner, "key", "digest", List.of(subject), "mock-model", "mock", "hash", now);
        assertThat(batch.states()).containsEntry("WAITING_EVENT", 1);
        assertThat(jobs.claim(1, Instant.now())).isEmpty();

        var command = outbox.due(Instant.now()).stream().filter(c -> c.event().aggregateId().equals(profile))
                .findFirst().orElseThrow().event();
        assertThat(command.jobId()).isNotNull();
        publisher.publish();
        waitUntil(() -> countInbox(command.eventId()) == 1);
        var claimed = jobs.claim(1, Instant.now()).getFirst();
        assertThat(claimed.id()).isEqualTo(command.jobId());
        kafka.send(LifecycleKafka.ENROLLMENT, profile.toString(), json.writeValueAsString(command)).get(5, TimeUnit.SECONDS);
        assertThat(jobs.status(owner, batch.id()).orElseThrow().states()).containsEntry("RUNNING", 1);
        assertThat(jobs.claim(1, Instant.now())).isEmpty();
    }

    @Test void redriveRepublishesOnlyCurrentDeadVersionWithOriginalId() throws Exception {
        var profile = UUID.randomUUID(); var owner = UUID.randomUUID(); var now = Instant.now();
        db.update("INSERT INTO biometric.profiles (id, subject_id, state) VALUES (?, ?, 'ACTIVE')", profile, UUID.randomUUID());
        tx.executeWithoutResult(ignored -> {
            outbox.append(profile, Type.ACTIVATED, now);
            outbox.append(profile, Type.REVOKED, now);
        });
        var ids = db.queryForList("SELECT id FROM biometric.lifecycle_outbox WHERE profile_id = ? ORDER BY aggregate_version",
                UUID.class, profile);
        db.update("UPDATE biometric.lifecycle_outbox SET state = 'DEAD', attempts = 5 WHERE profile_id = ?", profile);
        queueMetrics.sample();
        assertThat(metrics.get("unibio.biometric.outbox.depth").tag("state", "dead").gauge().value()).isGreaterThanOrEqualTo(2);
        assertThat(outbox.redrive(ids.getFirst(), owner, now)).isFalse();
        assertThat(outbox.redrive(ids.getLast(), owner, now)).isFalse();
        db.update("UPDATE biometric.profiles SET state = 'REVOKED' WHERE id = ?", profile);
        assertThat(outbox.redrive(ids.getLast(), owner, now)).isTrue();
        assertThat(outbox.redrive(ids.getLast(), owner, now)).isFalse();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.audit WHERE event = 'OUTBOX_EVENT_REDRIVEN' AND resource_id = ?",
                Integer.class, ids.getLast())).isOne();
        publisher.publish();
        waitUntil(() -> countInbox(ids.getLast()) == 1);
        assertThat(countInbox(ids.getFirst())).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.lifecycle_outbox WHERE profile_id = ?", Integer.class, profile)).isEqualTo(2);
    }

    private int countInbox(UUID eventId) {
        return db.queryForObject("SELECT COUNT(*) FROM biometric.lifecycle_inbox WHERE event_id = ?", Integer.class, eventId);
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(100);
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
