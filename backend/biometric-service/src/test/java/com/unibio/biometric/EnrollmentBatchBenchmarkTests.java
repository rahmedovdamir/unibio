package com.unibio.biometric;

import com.unibio.biometric.application.ConsentDocument;
import com.unibio.biometric.application.EnrollmentJobProcessor;
import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.EnrollmentJobStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "spring.datasource.url=${unibio.batch.jdbc-url:jdbc:h2:mem:enrollment-benchmark;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}")
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "unibio.batch.benchmark", matches = "true")
class EnrollmentBatchBenchmarkTests {
    private static final int SIZE = 30_000, WIDTH = 4;
    private static final Instant NOW = Instant.parse("2026-12-17T08:00:00Z");
    private static final String MODEL = "synthetic-fixture-v1", PAD = "synthetic-fixture-pad-v1";
    @Autowired EnrollmentJobStore jobs;
    @Autowired EnrollmentJobProcessor worker;
    @Autowired JdbcTemplate db;
    @Autowired ConsentDocument policy;

    @Test void orchestrationAndStorage() throws Exception {
        var subjects = IntStream.range(0, SIZE).mapToObj(index -> UUID.randomUUID()).toList();
        UUID owner = UUID.randomUUID();
        for (int offset = 0; offset < SIZE; offset += 500) {
            var group = subjects.subList(offset, offset + 500);
            db.batchUpdate("INSERT INTO biometric.profiles (id, subject_id, state) VALUES (?, ?, 'NOT_REGISTERED')",
                    group.stream().map(subject -> new Object[]{UUID.randomUUID(), subject}).toList());
            db.batchUpdate("""
                    INSERT INTO biometric.consents (id, subject_id, purpose, policy_version, document_hash,
                    evidence_reference, granted_at, expires_at) VALUES (?, ?, 'attendance.verification', ?, ?, 'mock-bench', ?, ?)
                    """, group.stream().map(subject -> new Object[]{UUID.randomUUID(), subject, ConsentDocument.VERSION, policy.hash(),
                    Timestamp.from(NOW.minusSeconds(30)), Timestamp.from(NOW.plusSeconds(86400))}).toList());
            assertThat(jobs.enqueue(owner, "bench-" + offset, "bench-" + offset, group, MODEL, ConsentDocument.VERSION,
                    policy.hash(), NOW).states()).containsEntry("QUEUED", group.size());
        }
        var abandoned = jobs.claim(WIDTH, NOW);
        assertThat(abandoned).hasSize(WIDTH);

        // Имитация остановки: первый worker исчез после commit lease, до вычисления.
        // Новый обработчик использует ту же БД после истечения lease, без нового enqueue.
        Instant restart = NOW.plusSeconds(31);
        var samples = new ArrayList<Long>(SIZE);
        long peakHeap = 0, start = System.nanoTime();
        try (ExecutorService pool = Executors.newFixedThreadPool(WIDTH)) {
            for (;;) {
                var chunk = jobs.claim(WIDTH, restart);
                if (chunk.isEmpty()) break;
                var futures = chunk.stream().map(job -> pool.submit(() -> {
                    long begin = System.nanoTime();
                    worker.process(job);
                    return System.nanoTime() - begin;
                })).toList();
                for (var future : futures) samples.add(future.get(30, TimeUnit.SECONDS));
                Runtime runtime = Runtime.getRuntime();
                peakHeap = Math.max(peakHeap, runtime.totalMemory() - runtime.freeMemory());
            }
        }
        long elapsed = System.nanoTime() - start;
        abandoned.forEach(worker::process);
        assertThat(samples).hasSize(SIZE);
        int completed = db.queryForObject("SELECT COUNT(*) FROM biometric.enrollment_jobs WHERE state = 'COMPLETED'", Integer.class);
        int recovered = db.queryForObject("SELECT COUNT(*) FROM biometric.enrollment_jobs WHERE attempts = 2 AND state = 'COMPLETED'", Integer.class);
        int candidates = db.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE ciphertext IS NOT NULL", Integer.class);
        assertThat(completed).isEqualTo(SIZE);
        assertThat(recovered).isEqualTo(WIDTH);
        assertThat(candidates).isEqualTo(SIZE);
        assertThat(db.queryForObject("SELECT COUNT(DISTINCT candidate_id) FROM biometric.enrollment_jobs", Integer.class)).isEqualTo(SIZE);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.profiles WHERE active_version_id IS NOT NULL", Integer.class)).isZero();
        long[] sorted = samples.stream().mapToLong(Long::longValue).sorted().toArray();
        System.out.printf(java.util.Locale.ROOT,
                "BATCH_BENCH jobs=%d errors=%d elapsed_s=%.2f throughput_per_s=%.2f p50_ms=%.2f p95_ms=%.2f p99_ms=%.2f "
                        + "peak_sampled_heap_mib=%.2f concurrency=%d recovered=%d ciphertext_versions=%d active=%d%n",
                completed, SIZE - completed, elapsed / 1e9, completed * 1e9 / elapsed,
                percentile(sorted, .50), percentile(sorted, .95), percentile(sorted, .99), peakHeap / 1048576d,
                WIDTH, recovered, candidates, 0);
    }

    private static double percentile(long[] samples, double quantile) {
        return samples[(int) Math.ceil(samples.length * quantile) - 1] / 1e6;
    }

    @TestConfiguration
    static class BenchmarkCandidates {
        @Bean @Primary Clock batchClock() { return Clock.fixed(NOW.plusSeconds(31), ZoneOffset.UTC); }
        @Bean @Primary BiometricEnginePort controlledEngine() {
            return new BiometricEnginePort() {
                @Override public ModelInfo modelInfo() { return new ModelInfo(MODEL, PAD, 2, "MOCK"); }
                @Override public Extracted extract(byte[] image, String version) {
                    if (image.length == 0 || !MODEL.equals(version)) throw new IllegalStateException();
                    return new Extracted(new float[]{1, 0}, true, MODEL, "MOCK");
                }
                @Override public Presentation evaluate(java.util.List<byte[]> frames, String challenge, String pad) {
                    throw new UnsupportedOperationException();
                }
                @Override public Comparison compare(float[] a, float[] b, String model, String source) {
                    throw new UnsupportedOperationException();
                }
            };
        }
    }
}
