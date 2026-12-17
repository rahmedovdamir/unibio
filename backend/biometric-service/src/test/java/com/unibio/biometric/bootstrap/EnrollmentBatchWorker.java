package com.unibio.biometric.bootstrap;

import com.unibio.biometric.application.EnrollmentJobProcessor;
import com.unibio.biometric.application.port.EnrollmentJobStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Component
@ConditionalOnProperty(name = "biometric.batch-worker-enabled", havingValue = "true")
class EnrollmentBatchWorker {
    private final int width;
    private final EnrollmentJobStore jobs;
    private final EnrollmentJobProcessor processor;
    private final ExecutorService enrollmentWorkers;
    private final Clock clock;

    EnrollmentBatchWorker(EnrollmentJobStore jobs, EnrollmentJobProcessor processor,
                          @Qualifier("enrollmentWorkers") ExecutorService enrollmentWorkers, Clock clock,
                          @Value("${biometric.batch-concurrency:2}") int width) {
        if (width < 1 || width > 4) throw new IllegalArgumentException("Batch concurrency must be 1..4");
        this.width = width;
        this.jobs = jobs;
        this.processor = processor;
        this.enrollmentWorkers = enrollmentWorkers;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${biometric.batch-delay:250}", scheduler = "enrollmentBatchScheduler")
    void work() {
        var claimed = jobs.claim(width, clock.instant());
        CompletableFuture.allOf(claimed.stream().map(job ->
                CompletableFuture.runAsync(() -> processor.process(job), enrollmentWorkers)).toArray(CompletableFuture[]::new)).join();
    }
}

@Configuration
@ConditionalOnProperty(name = "biometric.batch-worker-enabled", havingValue = "true")
class EnrollmentBatchWorkersConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    ExecutorService enrollmentWorkers() { return Executors.newFixedThreadPool(4); }

    @Bean org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler enrollmentBatchScheduler() {
        var scheduler = new org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("biometric-batch-");
        return scheduler;
    }
}
