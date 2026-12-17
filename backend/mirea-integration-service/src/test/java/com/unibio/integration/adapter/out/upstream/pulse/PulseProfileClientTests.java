package com.unibio.integration.adapter.out.upstream.pulse;

import com.google.protobuf.StringValue;
import com.google.protobuf.UnknownFieldSet;
import com.sun.net.httpserver.HttpServer;
import com.unibio.integration.adapter.out.upstream.pulse.grpc.GrpcWebCodec;
import com.unibio.integration.adapter.out.upstream.pulse.wire.PulseProfileWire.*;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.*;

class PulseProfileClientTests {
    private static final String TYPE = "application/grpc-web";
    private static final byte[] OK = trailers("grpc-status: 0\r\n");
    private static final byte[] USER = profile("fixture-student");
    private static final byte[] NO_USER = Response.newBuilder().setNotAuthorized(NotAuthorized.newBuilder()
            .setLoginUrl("https://unused.invalid/")).build().toByteArray();

    @Test
    void syntheticHttpOnlyUsesLoopbackAndReturnsMinimalIdentity() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/fixture", exchange -> {
            try (exchange) {
                byte[] body = exchange.getRequestBody().readAllBytes();
                byte[] expected = GrpcWebCodec.frame(Request.newBuilder().setAppUrl("https://pulse.mirea.ru")
                        .setLogourUrl(StringValue.of("https://pulse.mirea.ru")).build().toByteArray());
                boolean valid = "POST".equals(exchange.getRequestMethod()) && Arrays.equals(expected, body)
                        && exchange.getRequestHeaders().getFirst("Cookie") == null;
                byte[] response = join(GrpcWebCodec.frame(USER), OK);
                exchange.getResponseHeaders().set("Content-Type", TYPE);
                exchange.sendResponseHeaders(valid ? 200 : 400, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var profile = new PulseProfileClient(request -> loopback(server, request)).getMeInfo().orElseThrow();
            assertThat(profile.issuer()).isEqualTo("urn:unibio:provider:pulse");
            assertThat(profile.externalSubject()).isEqualTo("fixture-student");
            assertThat(profile.toString()).doesNotContain("fixture-student", "signature");
        } finally {
            server.stop(0);
        }
    }

    private static PulseProfileClient.Reply loopback(HttpServer server, byte[] request) throws IOException {
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/fixture");
        var conn = (HttpURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY);
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(2000);
            conn.setRequestProperty("Content-Type", TYPE);
            conn.setDoOutput(true);
            try (var out = conn.getOutputStream()) { out.write(request); }
            try (var in = conn.getInputStream()) {
                return new PulseProfileClient.Reply(conn.getResponseCode(), conn.getContentType(),
                        in.readNBytes(PulseProfileClient.MAX_BYTES + 1));
            }
        } finally {
            conn.disconnect();
        }
    }

    @Test
    void notAuthorizedIsNotAnIdentityAndTrailersCannotBeForgedByHeaders() {
        assertThat(client(200, TYPE, join(GrpcWebCodec.frame(NO_USER), OK)).getMeInfo()).isEmpty();
        byte[] data = GrpcWebCodec.frame(USER);
        for (var body : new byte[][] {
                data, OK, join(data, data, OK), join(data, OK, OK), join(OK, data), join(data, OK, new byte[1]),
                join(data, trailers("grpc-status: 16\r\n")), join(data, trailers("grpc-message: denied")),
                join(data, trailers("Grpc-Status: 7\r\ngrpc-status: 0")),
                join(data, trailers("grpc-status: 0\r\nbad")), join(data, trailers("grpc-status: 0\n")),
                join(new byte[] {1, 0, 0, 0, 0}, OK), new byte[] {0, 127, -1, -1, -1},
                Arrays.copyOf(data, data.length - 1), new byte[PulseProfileClient.MAX_BYTES + 1]}) {
            fails(client(200, TYPE, body));
        }
        fails(client(500, TYPE, join(data, OK)));
        fails(client(200, "text/html", join(data, OK)));
        fails(client(200, TYPE + "-text", join(data, OK)));
        fails(client(200, TYPE, "<html>".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void rejectsMalformedProtobufMissingOrAmbiguousSubjectAndRedactsExceptions() {
        for (var bytes : new byte[][] {
                {}, {10, 0}, {10, 3, 10}, profile(""), profile(" "), profile(" x"), profile("a\nb"),
                join(USER, USER), join(NO_USER, USER), join(USER, NO_USER),
                {10, 8, 10, 6, 10, 1, 97, 10, 1, 98}}) {
            fails(client(200, TYPE, join(GrpcWebCodec.frame(bytes), OK)));
        }
        fails(new PulseProfileClient(request -> { throw new IOException("signature-fake"); }));
    }

    private static PulseProfileClient client(int status, String type, byte[] body) {
        return new PulseProfileClient(request -> new PulseProfileClient.Reply(status, type, body));
    }

    private static void fails(PulseProfileClient client) {
        assertThatThrownBy(client::getMeInfo).isInstanceOf(UniversityIdentityException.class)
                .hasNoCause().hasMessageNotContaining("signature");
    }

    private static byte[] profile(String subject) {
        return Response.newBuilder().setAuthorized(Authorized.newBuilder().setUser(User.newBuilder()
                .setUserId(subject).setPhotoUrl("https://unused.invalid/fixture?signature=fake")
                .setMiddlename(StringValue.of("test")).setUserPreferences(StringValue.of("{}"))
                .addClaims(Claim.newBuilder().setType("role").setValue("admin"))))
                .setUnknownFields(UnknownFieldSet.newBuilder().mergeVarintField(121, 3).build())
                .build().toByteArray();
    }

    private static byte[] trailers(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(5 + bytes.length).put((byte) 0x80).putInt(bytes.length).put(bytes).array();
    }

    private static byte[] join(byte[]... parts) {
        ByteBuffer result = ByteBuffer.allocate(Arrays.stream(parts).mapToInt(b -> b.length).sum());
        for (var part : parts) result.put(part);
        return result.array();
    }
}
