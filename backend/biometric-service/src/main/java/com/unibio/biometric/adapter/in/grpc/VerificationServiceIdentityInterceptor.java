package com.unibio.biometric.adapter.in.grpc;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

import javax.crypto.spec.SecretKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

@Component
public class VerificationServiceIdentityInterceptor implements ServerInterceptor {
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private final JwtDecoder decoder;

    public VerificationServiceIdentityInterceptor(@Value("${biometric.internal.signing-key}") String encodedKey, Clock clock) {
        byte[] key = Base64.getDecoder().decode(encodedKey);
        if (key.length < 32) throw new IllegalArgumentException("Service identity key is too short");
        var tokens = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256")).macAlgorithm(MacAlgorithm.HS256).build();
        tokens.setJwtValidator(jwt -> {
            Instant now = Instant.now(clock), issued = jwt.getIssuedAt(), expires = jwt.getExpiresAt();
            boolean valid = "unibio-internal".equals(jwt.getClaimAsString("iss"))
                    && jwt.getAudience().contains("biometric-service") && issued != null && expires != null
                    && !issued.isAfter(now) && now.isBefore(expires) && expires.isAfter(issued)
                    && !expires.isAfter(issued.plusSeconds(60));
            return valid ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        });
        decoder = tokens;
    }
    @Override public <Q, S> ServerCall.Listener<Q> interceptCall(ServerCall<Q, S> call, Metadata headers, ServerCallHandler<Q, S> next) {
        String subject;
        try {
            var values = headers.getAll(AUTHORIZATION);
            if (values == null) throw new IllegalArgumentException();
            var iterator = values.iterator();
            String value = iterator.next();
            if (iterator.hasNext() || !value.startsWith("Bearer ")) throw new IllegalArgumentException();
            subject = decoder.decode(value.substring(7)).getSubject();
        } catch (RuntimeException exception) {
            call.close(Status.UNAUTHENTICATED.withDescription("Service identity is invalid"), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        if (!"attendance-service".equals(subject)) {
            call.close(Status.PERMISSION_DENIED.withDescription("Service is not authorized"), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        return next.startCall(call, headers);
    }
}
