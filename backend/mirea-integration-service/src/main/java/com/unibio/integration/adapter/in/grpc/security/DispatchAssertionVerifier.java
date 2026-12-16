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

@Component
public class DispatchAssertionVerifier {

    static final String PURPOSE = "attendance.dispatch";

    private final GrpcSecurityProperties.DispatchAssertion properties;
    private final HmacJwtVerifier tokens;

    @Autowired
    public DispatchAssertionVerifier(GrpcSecurityProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public DispatchAssertionVerifier(GrpcSecurityProperties properties, Clock clock) {
        this.properties = properties.getDispatchAssertion();
        this.tokens = new HmacJwtVerifier(this.properties.getSigningKey(), clock);
    }

    public void verify(String assertion, SubmitAttendanceCommand command) {
        Claims claims = tokens.verify(
                assertion,
                properties.getIssuer(),
                properties.getAudience(),
                properties.getMaxTokenTtl());
        claims.requiredString("jti");
        requireClaim(claims, "sub", command.userId().toString());
        requireClaim(claims, "purpose", PURPOSE);
        requireClaim(claims, "environment", properties.getEnvironment());
        requireClaim(claims, "operation_id", command.operationId().toString());
        requireClaim(claims, "operation_digest",
                AttendanceOperationDigest.of(command.operationId(), command.userId(), command.qrPayload()));
    }

    private static void requireClaim(Claims claims, String name, String expected) {
        String actual = claims.requiredString(name);
        if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8))) {
            throw new TokenValidationException();
        }
    }
}
