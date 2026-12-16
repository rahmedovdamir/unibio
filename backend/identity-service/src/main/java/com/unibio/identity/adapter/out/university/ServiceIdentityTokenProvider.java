package com.unibio.identity.adapter.out.university;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class ServiceIdentityTokenProvider {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final IntegrationGrpcClientProperties properties;
    private final Clock clock;

    String issue() {
        try {
            IntegrationGrpcClientProperties.ServiceIdentity identity = properties.getServiceIdentity();
            byte[] key = Base64.getDecoder().decode(identity.getSigningKey());
            if (key.length < 32 || identity.getTokenTtl().isZero() || identity.getTokenTtl().isNegative()) {
                throw new IllegalStateException("Invalid local service identity configuration");
            }
            Instant issuedAt = Instant.now(clock);
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", identity.getIssuer());
            claims.put("aud", identity.getAudience());
            claims.put("sub", identity.getSubject());
            claims.put("iat", issuedAt.getEpochSecond());
            claims.put("exp", issuedAt.plus(identity.getTokenTtl()).getEpochSecond());
            String header = encode(OBJECT_MAPPER.writeValueAsBytes(Map.of("alg", "HS256", "typ", "JWT")));
            String payload = encode(OBJECT_MAPPER.writeValueAsBytes(claims));
            String content = header + "." + payload;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return content + "." + encode(mac.doFinal(content.getBytes(StandardCharsets.US_ASCII)));
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot issue local service identity", exception);
        }
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
