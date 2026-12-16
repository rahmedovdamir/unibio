package com.unibio.integration.adapter.in.grpc.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

public final class HmacJwtVerifier {

    private static final int MAX_TOKEN_LENGTH = 16_384;
    private static final Duration CLOCK_SKEW = Duration.ofSeconds(5);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final byte[] signingKey;
    private final Clock clock;

    HmacJwtVerifier(String base64SigningKey, Clock clock) {
        try {
            this.signingKey = Base64.getDecoder().decode(base64SigningKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("gRPC signing key должен быть закодирован в Base64");
        }
        if (signingKey.length < 32) {
            throw new IllegalArgumentException("gRPC signing key должен содержать не менее 32 байт");
        }
        this.clock = clock;
    }

    Claims verify(String token, String issuer, String audience, Duration maxTokenTtl) {
        if (maxTokenTtl == null || maxTokenTtl.isZero() || maxTokenTtl.isNegative()) {
            throw new IllegalStateException("maxTokenTtl должен быть положительным");
        }
        try {
            return verifyInternal(token, issuer, audience, maxTokenTtl);
        } catch (TokenValidationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new TokenValidationException();
        }
    }

    private Claims verifyInternal(String token, String issuer, String audience, Duration maxTokenTtl)
            throws Exception {
        if (token == null || token.isBlank() || token.length() > MAX_TOKEN_LENGTH) {
            throw new TokenValidationException();
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw new TokenValidationException();
        }

        JsonNode header = OBJECT_MAPPER.readTree(Base64.getUrlDecoder().decode(parts[0]));
        if (header == null || !header.isObject()
                || !"HS256".equals(requiredText(header, "alg")) || header.has("crit")) {
            throw new TokenValidationException();
        }

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
        byte[] expectedSignature = mac.doFinal(
                (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        byte[] actualSignature = Base64.getUrlDecoder().decode(parts[2]);
        if (!MessageDigest.isEqual(expectedSignature, actualSignature)) {
            throw new TokenValidationException();
        }

        JsonNode payload = OBJECT_MAPPER.readTree(Base64.getUrlDecoder().decode(parts[1]));
        if (payload == null || !payload.isObject()) {
            throw new TokenValidationException();
        }
        Claims claims = new Claims(payload);
        if (!issuer.equals(claims.requiredString("iss")) || !audienceMatches(payload.get("aud"), audience)) {
            throw new TokenValidationException();
        }

        Instant issuedAt = Instant.ofEpochSecond(claims.requiredLong("iat"));
        Instant expiresAt = Instant.ofEpochSecond(claims.requiredLong("exp"));
        if (!expiresAt.isAfter(issuedAt)
                || Duration.between(issuedAt, expiresAt).compareTo(maxTokenTtl.plus(CLOCK_SKEW)) > 0) {
            throw new TokenValidationException();
        }

        Instant now = Instant.now(clock);
        if (!now.isBefore(expiresAt.plus(CLOCK_SKEW)) || now.plus(CLOCK_SKEW).isBefore(issuedAt)) {
            throw new TokenValidationException();
        }
        if (payload.has("nbf") && now.plus(CLOCK_SKEW)
                .isBefore(Instant.ofEpochSecond(claims.requiredLong("nbf")))) {
            throw new TokenValidationException();
        }
        return claims;
    }

    private static boolean audienceMatches(JsonNode audience, String expected) {
        if (audience == null) {
            return false;
        }
        if (audience.isTextual()) {
            return expected.equals(audience.textValue());
        }
        if (audience.isArray()) {
            for (JsonNode value : audience) {
                if (value.isTextual() && expected.equals(value.textValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String requiredText(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new TokenValidationException();
        }
        return value.textValue();
    }

    record Claims(JsonNode payload) {

        String requiredString(String name) {
            return requiredText(payload, name);
        }

        long requiredLong(String name) {
            JsonNode value = payload.get(name);
            if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
                throw new TokenValidationException();
            }
            return value.longValue();
        }
    }

    public static final class TokenValidationException extends RuntimeException {

        TokenValidationException() {
            super("Invalid token", null, false, false);
        }
    }
}
