package com.unibio.integration.adapter.in.grpc.security;

import com.unibio.integration.adapter.in.grpc.security.HmacJwtVerifier.Claims;
import com.unibio.integration.adapter.in.grpc.security.HmacJwtVerifier.TokenValidationException;
import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.domain.model.AttendanceOperationDigest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import com.unibio.integration.application.port.out.DispatchAuthorizationPort.Intent;

@Component
public class DispatchAssertionVerifier {

    static final String PURPOSE = "attendance.dispatch.intent";

    private final GrpcSecurityProperties.DispatchAssertion properties;
    private final HmacJwtVerifier tokens;
    private final Clock clock;

    @Autowired
    public DispatchAssertionVerifier(GrpcSecurityProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public DispatchAssertionVerifier(GrpcSecurityProperties properties, Clock clock) {
        this.properties = properties.getDispatchAssertion();
        this.clock = clock;
        this.tokens = new HmacJwtVerifier(this.properties.getSigningKey(), clock);
    }

    public Intent verify(String assertion, SubmitAttendanceCommand command) {
        Claims claims = tokens.verify(
                assertion,
                properties.getIssuer(),
                properties.getAudience(),
                properties.getMaxTokenTtl());
        if (!java.util.Set.of("mock", "pulse").contains(properties.getEnvironment())) throw new TokenValidationException();
        Instant expires = Instant.ofEpochSecond(claims.requiredLong("exp"));
        if (!clock.instant().isBefore(expires) || expires.isAfter(clock.instant().plusSeconds(15))) {
            throw new TokenValidationException();
        }
        requireClaim(claims, "sub", command.userId().toString());
        requireClaim(claims, "purpose", PURPOSE);
        requireClaim(claims, "environment", properties.getEnvironment());
        requireClaim(claims, "operation_id", command.operationId().toString());
        String digest = AttendanceOperationDigest.of(command.operationId(), command.userId(), command.qrPayload());
        requireClaim(claims, "operation_digest", digest);
        String binding = claims.requiredString("session_binding");
        if (!binding.matches("[a-f0-9]{64}")) throw new TokenValidationException();
        return new Intent(uuid(claims.requiredString("jti")), command.userId(), command.operationId(),
                digest, binding, uuid(claims.requiredString("template_version")),
                uuid(claims.requiredString("consent_id")), properties.getEnvironment(), expires);
    }

    private static UUID uuid(String input) {
        try {
            UUID id = UUID.fromString(input);
            if (!id.toString().equals(input)) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException invalid) {
            throw new TokenValidationException();
        }
    }

    private static void requireClaim(Claims claims, String name, String expected) {
        String actual = claims.requiredString(name);
        if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8))) {
            throw new TokenValidationException();
        }
    }
}
