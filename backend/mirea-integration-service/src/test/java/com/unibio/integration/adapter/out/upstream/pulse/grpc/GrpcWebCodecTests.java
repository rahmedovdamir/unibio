package com.unibio.integration.adapter.out.upstream.pulse.grpc;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GrpcWebCodecTests {

    @Test
    void decodesMessageAndTrailers() {
        byte[] message = {1, 2, 3};
        byte[] trailers = "grpc-status: 0\r\nserver: test\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] trailerFrame = ByteBuffer.allocate(trailers.length + 5)
                .put((byte) 0x80)
                .putInt(trailers.length)
                .put(trailers)
                .array();
        byte[] body = ByteBuffer.allocate(message.length + 5 + trailerFrame.length)
                .put(GrpcWebCodec.frame(message))
                .put(trailerFrame)
                .array();

        GrpcWebCodec.GrpcWebResponse response = GrpcWebCodec.decode(body, "application/grpc-web+proto");

        assertThat(response.firstMessage()).containsExactly(message);
        assertThat(response.trailers()).containsEntry("grpc-status", "0");
    }

    @Test
    void decodesGrpcWebText() {
        byte[] body = GrpcWebCodec.frame(new byte[] {8, 1});
        String encoded = Base64.getEncoder().encodeToString(body);

        GrpcWebCodec.GrpcWebResponse response = GrpcWebCodec.decode(
                encoded.getBytes(StandardCharsets.UTF_8), "application/grpc-web-text");

        assertThat(response.firstMessage()).containsExactly(8, 1);
    }

    @Test
    void rejectsTruncatedFrame() {
        assertThatThrownBy(() -> GrpcWebCodec.decode(new byte[] {0, 0, 0}, "application/grpc-web+proto"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Truncated");
    }
}

