package com.unibio.biometric;

import com.sun.net.httpserver.HttpServer;
import com.unibio.biometric.application.EnrollmentJobProcessor;
import com.unibio.biometric.application.port.EnrollmentJobStore;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@ActiveProfiles("test")
@AutoConfigureObservability
@DirtiesContext
class ObservabilityExportTests {
    private static final CountDownLatch TRACE = new CountDownLatch(1);
    private static final CountDownLatch METRIC = new CountDownLatch(1);
    private static final CountDownLatch WORKER = new CountDownLatch(1);
    private static final String MOCK_SECRET = "not-a-real-secret-otlp-fixture";
    private static final AtomicBoolean LEFT_PROCESS = new AtomicBoolean(false);
    private static HttpServer collector;
    @LocalServerPort int port;
    @Autowired MeterRegistry meters;
    @Autowired EnrollmentJobProcessor worker;
    @MockitoBean EnrollmentJobStore jobs;

    @DynamicPropertySource
    static void exportToLocalCollector(DynamicPropertyRegistry properties) throws IOException {
        collector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        collector.createContext("/v1/traces", exchange -> {
            String envelope = new String(exchange.getRequestBody().readNBytes(262_144), StandardCharsets.ISO_8859_1);
            if (envelope.contains(MOCK_SECRET)) LEFT_PROCESS.set(true);
            if (envelope.contains("/api/v1/biometrics/consent-document")) TRACE.countDown();
            if (envelope.contains("unibio.biometric.batch.process")) WORKER.countDown();
            exchange.getResponseHeaders().set("Content-Type", "application/x-protobuf");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        collector.createContext("/v1/metrics", exchange -> {
            String envelope = new String(exchange.getRequestBody().readNBytes(262_144), StandardCharsets.ISO_8859_1);
            if (envelope.contains("unibio.biometric.test.export")) METRIC.countDown();
            exchange.getResponseHeaders().set("Content-Type", "application/x-protobuf");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        collector.start();
        String root = "http://127.0.0.1:" + collector.getAddress().getPort();
        properties.add("management.tracing.enabled", () -> true);
        properties.add("management.tracing.sampling.probability", () -> 1.0d);
        properties.add("management.tracing.opentelemetry.export.schedule-delay", () -> "100ms");
        properties.add("management.otlp.tracing.export.enabled", () -> true);
        properties.add("management.otlp.tracing.endpoint", () -> root + "/v1/traces");
        properties.add("management.otlp.metrics.export.enabled", () -> true);
        properties.add("management.otlp.metrics.export.step", () -> "1s");
        properties.add("management.otlp.metrics.export.url", () -> root + "/v1/metrics");
    }

    @AfterAll static void stopCollector() {
        if (collector != null) collector.stop(0);
    }

    @Test void exportsTraceAndMeterWithoutAnExternalCollector() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/biometrics/consent-document"))
                .timeout(Duration.ofSeconds(3)).GET().build();
        var result = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());
        assertThat(result.statusCode()).isEqualTo(200);
        meters.counter("unibio.biometric.test.export", "outcome", "test").increment();
        assertThat(TRACE.await(8, TimeUnit.SECONDS)).isTrue();
        assertThat(METRIC.await(8, TimeUnit.SECONDS)).isTrue();
        var job = new EnrollmentJobStore.Job(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "test", UUID.randomUUID(), 1);
        when(jobs.eligibleSubject(eq(job), anyString(), anyString(), any())).thenThrow(new IllegalStateException(MOCK_SECRET));
        doThrow(new IllegalStateException(MOCK_SECRET)).when(jobs).fail(eq(job), eq("RETRY_WAIT"), any());
        worker.process(job);
        assertThat(WORKER.await(8, TimeUnit.SECONDS)).isTrue();
        assertThat(LEFT_PROCESS).isFalse();
    }
}
