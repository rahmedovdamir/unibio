package com.unibio.integration.adapter.out.upstream.pulse;

import com.sun.net.httpserver.HttpServer;
import com.unibio.integration.adapter.out.upstream.pulse.grpc.GrpcWebCodec;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.domain.model.AttendanceDispatchStatus;
import com.unibio.integration.domain.model.AttendanceQrToken;
import com.unibio.integration.domain.model.ExternalSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class PulseAttendanceClientTests {

    private static final String TOKEN = "5f123f84-20c4-4ca2-9f62-99f9f5750001";

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsSingleGrpcWebRequestAndMapsConfirmation() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        byte[] response = GrpcWebCodec.frame(new byte[] {0x0a, 0x02, 0x08, 0x01});
        startServer(exchange -> {
            calls.incrementAndGet();
            assertThat(exchange.getRequestHeaders().getFirst("Cookie")).contains("Pulse.Auth.Cookie=test-cookie");
            assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer test-access");
            byte[] request = exchange.getRequestBody().readAllBytes();
            assertThat(request).isNotEmpty();
            exchange.getResponseHeaders().set("Content-Type", "application/grpc-web+proto");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        PulseAttendanceClient client = client(Duration.ofSeconds(2));

        AttendanceDispatchResult result = client.selfApprove(new AttendanceQrToken(TOKEN), session());

        assertThat(result.status()).isEqualTo(AttendanceDispatchStatus.CONFIRMED);
        assertThat(calls).hasValue(1);
    }

    @Test
    void mapsUnauthorizedToRejectedWithoutRetry() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        startServer(exchange -> {
            calls.incrementAndGet();
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        PulseAttendanceClient client = client(Duration.ofSeconds(2));

        AttendanceDispatchResult result = client.selfApprove(new AttendanceQrToken(TOKEN), session());

        assertThat(result.status()).isEqualTo(AttendanceDispatchStatus.REJECTED);
        assertThat(calls).hasValue(1);
    }

    @Test
    void mapsHtmlLoginPageToRejected() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        startServer(exchange -> {
            calls.incrementAndGet();
            byte[] body = "<html>keycloak signin</html>".getBytes();
            exchange.getResponseHeaders().set("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        PulseAttendanceClient client = client(Duration.ofSeconds(2));

        AttendanceDispatchResult result = client.selfApprove(new AttendanceQrToken(TOKEN), session());

        assertThat(result.status()).isEqualTo(AttendanceDispatchStatus.REJECTED);
        assertThat(calls).hasValue(1);
    }

    @Test
    void mapsTimeoutToUnknownWithoutRetry() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        startServer(exchange -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(250);
                exchange.sendResponseHeaders(200, -1);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        PulseAttendanceClient client = client(Duration.ofMillis(50));

        AttendanceDispatchResult result = client.selfApprove(new AttendanceQrToken(TOKEN), session());

        assertThat(result.status()).isEqualTo(AttendanceDispatchStatus.UNKNOWN);
        assertThat(calls).hasValue(1);
    }

    private PulseAttendanceClient client(Duration timeout) {
        PulseProperties properties = new PulseProperties();
        properties.setBaseUrl(URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
        properties.setConnectTimeout(Duration.ofSeconds(1));
        properties.setRequestTimeout(timeout);
        return new PulseAttendanceClient(properties);
    }

    private ExternalSession session() {
        return new ExternalSession(
                UUID.randomUUID(),
                Instant.now().plusSeconds(3600),
                Map.of(
                        "Pulse.Auth.Cookie", "test-cookie",
                        "access_token", "test-access",
                        "__internal", "must-not-be-sent"));
    }

    private void startServer(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/rtu_tc.attendance.api.AttendanceService/SelfApproveAttendanceThroughQRCode", handler);
        server.start();
    }
}
