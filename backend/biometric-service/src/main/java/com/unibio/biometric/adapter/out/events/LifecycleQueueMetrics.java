package com.unibio.biometric.adapter.out.events;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicLongArray;

@Component
@ConditionalOnProperty(name = "biometric.kafka-enabled", havingValue = "true")
class LifecycleQueueMetrics {
    private static final List<String> STATES = List.of("pending_due", "leases_expired", "dead");
    private final AtomicLongArray values = new AtomicLongArray(STATES.size());
    private final LifecycleOutbox store;
    private final Clock clock;
    private final MeterRegistry metrics;

    LifecycleQueueMetrics(LifecycleOutbox store, Clock clock, MeterRegistry metrics) {
        this.store = store;
        this.clock = clock;
        this.metrics = metrics;
        for (int i = 0; i < STATES.size(); i++) {
            int index = i;
            io.micrometer.core.instrument.Gauge.builder("unibio.biometric.outbox.depth", values, v -> v.get(index))
                    .tag("state", STATES.get(i)).register(metrics);
        }
    }

    @Scheduled(fixedDelay = 15000, initialDelay = 1000, scheduler = "lifecycleKafkaScheduler")
    void sample() {
        var now = clock.instant();
        try {
            values.set(0, store.sampleCount("PENDING", now));
            values.set(1, store.sampleCount("LEASED", now));
            values.set(2, store.sampleCount("DEAD", now.plusSeconds(300)));
        } catch (RuntimeException unavailable) {
            // Отсутствие свежего измерения нельзя превращать в нулевую глубину очереди.
            metrics.counter("unibio.biometric.outbox.sample.errors").increment();
        }
    }
}
