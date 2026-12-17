package com.unibio.biometric.adapter.out.events;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.concurrent.TimeUnit;
import io.micrometer.core.instrument.MeterRegistry;

@Configuration
@ConditionalOnProperty(name = "biometric.kafka-enabled", havingValue = "true")
class LifecycleKafkaConfiguration {
    @Bean ThreadPoolTaskScheduler taskScheduler() { return scheduler("biometric-cleanup-"); }
    @Bean ThreadPoolTaskScheduler lifecycleKafkaScheduler() { return scheduler("biometric-lifecycle-kafka-"); }

    private static ThreadPoolTaskScheduler scheduler(String prefix) {
        var pool = new ThreadPoolTaskScheduler();
        pool.setPoolSize(1);
        pool.setThreadNamePrefix(prefix);
        return pool;
    }

    @Bean DefaultErrorHandler lifecycleKafkaErrors(KafkaTemplate<String, String> kafka, MeterRegistry metrics) {
        return new DefaultErrorHandler((record, error) -> {
            try {
                // Не копируем key, payload или исключение, даже если исходный envelope повреждён.
                kafka.send(LifecycleKafka.ENROLLMENT.equals(record.topic())
                        ? "biometric.enrollment.dlq.v1" : "biometric.lifecycle.dlq.v1",
                        record.partition() + ":" + record.offset(),
                        "{\"schema_version\":1,\"code\":\"LIFECYCLE_EVENT_REJECTED\"}").get(4, TimeUnit.SECONDS);
                metrics.counter("unibio.biometric.kafka.dlq", "outcome", "published").increment();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("DLQ write interrupted");
            } catch (Exception unavailable) {
                metrics.counter("unibio.biometric.kafka.dlq", "outcome", "unavailable").increment();
                throw new IllegalStateException("DLQ unavailable");
            }
        }, new FixedBackOff(1_000L, 3));
    }
}
