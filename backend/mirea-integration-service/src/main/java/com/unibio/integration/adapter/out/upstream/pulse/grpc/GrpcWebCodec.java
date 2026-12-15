package com.unibio.integration.adapter.out.upstream.pulse.grpc;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class GrpcWebCodec {

    private static final int MAX_FRAME_SIZE = 1_048_576;

    private GrpcWebCodec() {
    }

    public static byte[] frame(byte[] payload) {
        return ByteBuffer.allocate(payload.length + 5)
                .put((byte) 0)
                .putInt(payload.length)
                .put(payload)
                .array();
    }

    public static GrpcWebResponse decode(byte[] body, String contentType) {
        byte[] data = contentType != null && contentType.contains("grpc-web-text")
                ? Base64.getMimeDecoder().decode(body)
                : body;
        List<byte[]> messages = new ArrayList<>();
        Map<String, String> trailers = new LinkedHashMap<>();
        int position = 0;
        while (position < data.length) {
            if (data.length - position < 5) {
                throw new IllegalArgumentException("Truncated gRPC-Web frame header");
            }
            int flag = Byte.toUnsignedInt(data[position]);
            int length = ByteBuffer.wrap(data, position + 1, 4).getInt();
            position += 5;
            if (length < 0 || length > MAX_FRAME_SIZE || length > data.length - position) {
                throw new IllegalArgumentException("Invalid gRPC-Web frame length");
            }
            byte[] payload = new byte[length];
            System.arraycopy(data, position, payload, 0, length);
            position += length;
            if (flag == 0) {
                messages.add(payload);
            } else if (flag == 0x80) {
                parseTrailers(payload, trailers);
            } else {
                throw new IllegalArgumentException("Unsupported gRPC-Web frame flag");
            }
        }
        return new GrpcWebResponse(messages, trailers);
    }

    private static void parseTrailers(byte[] payload, Map<String, String> trailers) {
        String value = new String(payload, StandardCharsets.UTF_8);
        for (String line : value.split("\\r?\\n")) {
            int separator = line.indexOf(':');
            if (separator > 0) {
                trailers.put(
                        line.substring(0, separator).trim().toLowerCase(),
                        line.substring(separator + 1).trim());
            }
        }
    }

    public record GrpcWebResponse(List<byte[]> messages, Map<String, String> trailers) {
        public GrpcWebResponse {
            messages = List.copyOf(messages);
            trailers = Map.copyOf(trailers);
        }

        public byte[] firstMessage() {
            if (messages.isEmpty()) {
                throw new IllegalArgumentException("gRPC-Web response has no messages");
            }
            return messages.get(0);
        }
    }
}
