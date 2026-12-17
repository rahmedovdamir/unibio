package com.unibio.integration.adapter.out.upstream.pulse;

import com.sun.net.httpserver.HttpServer;
import com.unibio.integration.adapter.out.upstream.pulse.grpc.GrpcWebCodec;
import com.unibio.integration.adapter.out.upstream.pulse.wire.PulseProfileWire.*;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static com.unibio.integration.application.port.in.CredentialLoginUseCase.Status;

class PulseHttpLoginFlowTests {
    private HttpServer server;
    private URI origin;
    private URI sso;
    private HttpServer ssoServer;
    private PulseLoginProperties properties;
    private String mode = "otp";
    private String photoType = "image/jpeg";
    private byte[] image = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 1};
    private int callbacks;
    private int profiles;

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        ssoServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        sso = URI.create("http://127.0.0.1:" + ssoServer.getAddress().getPort());
        properties = new PulseLoginProperties();
        properties.setPulse(origin); properties.setSso(sso); properties.setAllowLoopbackHttp(true);
        com.sun.net.httpserver.HttpHandler handler = exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                byte[] requestBody = exchange.getRequestBody().readAllBytes();
                String body = new String(requestBody, StandardCharsets.UTF_8);
                String html = "";
                int status = 200;
                switch (path) {
                    case "/api/auth/login" -> {
                        exchange.getResponseHeaders().add("Set-Cookie", ".AspNetCore.Correlation.fixture=nonce; Path=/; HttpOnly");
                        exchange.getResponseHeaders().add("Location", sso + "/realms/mirea/login-actions/authenticate?state=fixture-state");
                        status = 302;
                    }
                    case "/realms/mirea/login-actions/authenticate" -> {
                        if (exchange.getRequestMethod().equals("GET")) html = context("qr-login", "/realms/mirea/login-actions/authenticate");
                        else if (!body.contains("username=fixture") || !body.contains("password=fixture-password")) html = context("qr-login", "/realms/mirea/login-actions/authenticate");
                        else if (mode.equals("foreign")) html = context("login-otp", "https://outside.invalid/steal");
                        else if (mode.equals("required")) html = context("webauthn-authenticate", "/realms/mirea/login-actions/authenticate");
                        else if (mode.equals("no-mfa") || mode.equals("bad-state")) html = callback();
                        else html = context(mode.equals("email") ? "email-code-form" : mode.equals("max") ? "login-max-otp" : "login-otp", "/realms/mirea/login-actions/otp");
                    }
                    case "/realms/mirea/login-actions/otp" -> {
                        String field = mode.equals("email") ? "emailCode" : mode.equals("max") ? "code" : "otp";
                        if (body.contains(field + "=123456") && (field.equals("otp") || body.contains("login=true"))) html = callback();
                        else html = context("login-otp", "/realms/mirea/login-actions/otp");
                    }
                    case "/s3/b-photos/fixture-stable-id" -> {
                        exchange.getResponseHeaders().set("Content-Type", photoType);
                        exchange.sendResponseHeaders(200, image.length); exchange.getResponseBody().write(image); return;
                    }
                    case "/rtu_tc.attendance.api.LessonService/GetAvailableLessonsOfVisitingLogs" -> {
                        assertThat(requestBody[5]).isEqualTo((byte) 18);
                        var stamp = com.google.protobuf.Timestamp.newBuilder().setSeconds(1797498000L).build();
                        var lesson = com.unibio.integration.adapter.out.upstream.pulse.wire.PulseLessonsWire.Lesson.newBuilder()
                                .setId("00000000-0000-4000-8000-000000000001").setStart(stamp)
                                .setEnd(stamp.toBuilder().setSeconds(stamp.getSeconds() + 5400))
                                .setIsPreview(true).setDiscipline(com.unibio.integration.adapter.out.upstream.pulse.wire.PulseLessonsWire.Discipline.newBuilder().setTitle("Fixture lesson"));
                        byte[] data = GrpcWebCodec.frame(com.unibio.integration.adapter.out.upstream.pulse.wire.PulseLessonsWire.Response.newBuilder().addStudentLessonInfo(com.unibio.integration.adapter.out.upstream.pulse.wire.PulseLessonsWire.StudentLesson.newBuilder().setLessonCompact(lesson)).build().toByteArray());
                        byte[] trailers = "grpc-status: 0\r\n".getBytes(StandardCharsets.US_ASCII);
                        byte[] reply = ByteBuffer.allocate(data.length + 5 + trailers.length).put(data).put((byte)128).putInt(trailers.length).put(trailers).array();
                        exchange.getResponseHeaders().set("Content-Type", "application/grpc-web");
                        exchange.sendResponseHeaders(200, reply.length); exchange.getResponseBody().write(reply); return;
                    }
                    case "/api/mireaauth" -> {
                        callbacks++;
                        exchange.getResponseHeaders().add("Set-Cookie", "Pulse.Auth.Cookie=chunks-1; Path=/; HttpOnly");
                        exchange.getResponseHeaders().add("Set-Cookie", "Pulse.Auth.CookieC1=fixture-ticket; Path=/; HttpOnly");
                        exchange.getResponseHeaders().add("Location", "/"); status = 302;
                    }
                    case "/rtu_tc.rtu_attend.app.UserService/GetMeInfo" -> {
                        profiles++;
                        if (!exchange.getRequestHeaders().getFirst("Cookie").contains("Pulse.Auth.CookieC1=fixture-ticket")) throw new AssertionError("Missing session chunks");
                        byte[] user = GrpcWebCodec.frame(Response.newBuilder().setAuthorized(Authorized.newBuilder()
                                .setUser(User.newBuilder().setUserId("fixture-stable-id").setFirstname("Fixture").setLastname("Student")
                                        .setEmail("fixture@example.invalid").setPhotoUrl(origin + "/s3/b-photos/fixture-stable-id"))).build().toByteArray());
                        byte[] trailers = "grpc-status: 0\r\n".getBytes(StandardCharsets.US_ASCII);
                        byte[] reply = ByteBuffer.allocate(user.length + 5 + trailers.length).put(user).put((byte) 128).putInt(trailers.length).put(trailers).array();
                        exchange.getResponseHeaders().set("Content-Type", "application/grpc-web");
                        exchange.sendResponseHeaders(200, reply.length); exchange.getResponseBody().write(reply); return;
                    }
                }
                byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html");
                exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
                if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            }
        };
        server.createContext("/", handler); ssoServer.createContext("/", handler);
        server.start(); ssoServer.start();
    }
    @AfterEach void stop() { server.stop(0); ssoServer.stop(0); }
    private String context(String page, String action) {
        return "<script>var kcContext={\"pageId\":\"" + page + "\",\"loginAction\":\"" + sso.resolve(action) + "\"};</script>";
    }
    private String callback() {
        return "<form method='post' action='" + origin + "/api/mireaauth'><input type='hidden' name='code' value='fixture-code'>"
                + "<input type='hidden' name='state' value='" + (mode.equals("bad-state") ? "other" : "fixture-state") + "'></form>";
    }
    private PulseHttpLoginFlow flow() { return new PulseHttpLoginFlow(properties, Clock.systemUTC()); }
    @Test void resumesMfaFromSerializedCookiesAndUsesOnlyVerifiedProfile() {
        var first = flow().login("fixture", "fixture-password");
        assertThat(first.status()).isEqualTo(Status.CHALLENGE_REQUIRED);
        assertThat(callbacks).isZero(); assertThat(profiles).isZero();
        assertThat(first.context().toString()).doesNotContain("fixture-password");
        var retry = flow().complete(first.context(), "000000");
        assertThat(retry.status()).isEqualTo(Status.CHALLENGE_REQUIRED);
        var result = flow().complete(retry.context(), "123456");
        assertThat(result.status()).isEqualTo(Status.AUTHENTICATED);
        assertThat(result.subject()).isEqualTo("fixture-stable-id");
        assertThat(result.context()).containsKeys("__pulse_cookie_jar", "__pulse_expires", "Pulse.Auth.CookieC1");
        assertThat(result.context().toString()).doesNotContain("Correlation", "fixture-password", "fixture-code");
        assertThat(callbacks).isOne(); assertThat(profiles).isOne();
    }
    @Test void supportsBothApprovedCodeForms() {
        for (String value : new String[]{"email", "max"}) {
            mode = value;
            var first = flow().login("fixture", "fixture-password");
            assertThat(flow().complete(first.context(), "123456").status()).isEqualTo(Status.AUTHENTICATED);
        }
    }
    @Test void supportsNoMfaButRejectsIncorrectPassword() {
        mode = "no-mfa";
        assertThat(flow().login("fixture", "wrong").status()).isEqualTo(Status.FAILED);
        assertThat(flow().login("fixture", "fixture-password").status()).isEqualTo(Status.AUTHENTICATED);
    }
    @Test void refusesForeignActionAndCallbackStateMismatch() {
        for (String value : new String[]{"foreign", "bad-state"}) {
            mode = value;
            assertThatThrownBy(() -> flow().login("fixture", "fixture-password")).isInstanceOf(UniversityIdentityException.class);
        }
        assertThat(callbacks).isZero(); assertThat(profiles).isZero();
    }
    @Test void requiredActionsAreNotApprovedAutomatically() {
        mode = "required";
        assertThat(flow().login("fixture", "fixture-password").status()).isEqualTo(Status.REQUIRED_ACTION);
        assertThat(callbacks).isZero();
    }
    @Test void photoUsesFreshProfileAndRejectsAnotherSubject() {
        mode = "no-mfa";
        var authenticated = flow().login("fixture", "fixture-password");
        var credentials = new java.util.LinkedHashMap<>(authenticated.context());
        credentials.put("__pulse_user_id", authenticated.subject());
        var external = new com.unibio.integration.domain.model.ExternalSession(java.util.UUID.randomUUID(), java.time.Instant.now().plusSeconds(60), credentials);
        assertThat(flow().enrollmentPhoto(external)).containsExactly(image);
        photoType = "application/octet-stream";
        assertThat(flow().enrollmentPhoto(external)).containsExactly(image);
        image = "<html>".getBytes(StandardCharsets.US_ASCII);
        assertThatThrownBy(() -> flow().enrollmentPhoto(external)).isInstanceOf(UniversityIdentityException.class);
        assertThat(credentials).containsEntry("__pulse_display_name", "Student Fixture");
        assertThat(credentials).doesNotContainKey("photoUrl");
        credentials.put("__pulse_user_id", "another-subject");
        var other = new com.unibio.integration.domain.model.ExternalSession(external.userId(), external.expiresAt(), credentials);
        assertThatThrownBy(() -> flow().enrollmentPhoto(other)).isInstanceOf(UniversityIdentityException.class);
    }

    @Test void realLessonContractKeepsUpstreamIdsAndTimestamps() {
        mode = "no-mfa";
        var authenticated = flow().login("fixture", "fixture-password");
        var external = new com.unibio.integration.domain.model.ExternalSession(java.util.UUID.randomUUID(), java.time.Instant.now().plusSeconds(60), authenticated.context());
        var day = java.time.Instant.ofEpochSecond(1797498000L).atOffset(java.time.ZoneOffset.ofHours(3)).toLocalDate();
        var lessons = flow().lessons(external, day, day);
        assertThat(lessons).hasSize(1);
        assertThat(lessons.getFirst().id().toString()).isEqualTo("00000000-0000-4000-8000-000000000001");
        assertThat(lessons.getFirst().title()).isEqualTo("Fixture lesson · Предварительно");
        assertThat(lessons.getFirst().endsAt()).isAfter(lessons.getFirst().startsAt());
    }

    @Test void rejectsPlainHttpOutsideExplicitLocalFixture() {
        properties.setAllowLoopbackHttp(false);
        assertThatIllegalArgumentException().isThrownBy(this::flow);
        properties.setAllowLoopbackHttp(true); properties.setTimeout(Duration.ofSeconds(21));
        assertThatIllegalArgumentException().isThrownBy(this::flow);
    }
}
