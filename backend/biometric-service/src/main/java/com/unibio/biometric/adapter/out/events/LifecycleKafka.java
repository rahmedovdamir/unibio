package com.unibio.biometric.adapter.out.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Component
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "biometric.kafka-enabled", havingValue = "true")
class LifecycleKafka {
    static final String TOPIC = "biometric.lifecycle.events.v1";
    static final String ENROLLMENT = "biometric.enrollment.commands.v1";
    private final LifecycleOutbox store;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final Clock clock;
    private final MeterRegistry metrics;

    @Scheduled(fixedDelayString = "${biometric.outbox-delay:1000}", scheduler = "lifecycleKafkaScheduler")
    void publish() {
        for (var candidate : store.due(Instant.now(clock))) {
            var claim = store.claim(candidate, Instant.now(clock));
            if (claim == null) continue;
            try {
                var event = candidate.event();
                kafka.send(event.jobId() == null ? TOPIC : ENROLLMENT, event.aggregateId().toString(), json.writeValueAsString(event)).get(4, TimeUnit.SECONDS);
                store.markPublished(candidate, claim, Instant.now(clock));
                metrics.counter("unibio.biometric.outbox.publish", "outcome", "sent").increment();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return; // Лизинг истечёт; другой worker сможет забрать запись.
            } catch (Exception failure) {
                boolean dead = store.retry(candidate, claim, Instant.now(clock));
                metrics.counter("unibio.biometric.outbox.publish", "outcome", dead ? "dead" : "retry").increment();
                log.warn("Доставка lifecycle event отложена: type={}", failure.getClass().getSimpleName());
            }
        }
    }

    @KafkaListener(topics = {TOPIC, ENROLLMENT}, groupId = "biometric-lifecycle-inbox-v1")
    void receive(ConsumerRecord<String, String> record) {
        if (record.value() == null || record.value().length() > 2048) throw new IllegalArgumentException("Invalid envelope");
        LifecycleEvent event;
        try { event = json.readValue(record.value(), LifecycleEvent.class); }
        catch (JsonProcessingException malformed) { throw new IllegalArgumentException("Invalid envelope"); }
        if (event == null || event.eventId() == null || event.aggregateId() == null || event.eventType() == null
                || event.schemaVersion() != 1 || !"biometric-service".equals(event.source())
                || event.aggregateVersion() < 1 || event.occurredAt() == null
                || !event.aggregateId().toString().equals(record.key())) throw new IllegalArgumentException("Invalid envelope");
        boolean command = event.eventType() == com.unibio.biometric.application.port.BiometricLifecycleEvents.Type.ENROLLMENT_REQUESTED;
        if (command != (event.jobId() != null) || !(command ? ENROLLMENT : TOPIC).equals(record.topic())) {
            throw new IllegalArgumentException("Invalid envelope");
        }
        // Offset подтверждается контейнером после возврата, то есть после commit inbox.
        store.receive(event, Instant.now(clock));
    }
}
