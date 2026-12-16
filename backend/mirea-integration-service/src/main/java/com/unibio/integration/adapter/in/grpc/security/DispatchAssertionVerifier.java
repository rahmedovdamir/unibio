package com.unibio.integration.adapter.in.grpc.security;

import com.unibio.integration.adapter.in.grpc.security.HmacJwtVerifier.Claims;
import com.unibio.integration.adapter.in.grpc.security.HmacJwtVerifier.TokenValidationException;
import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;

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
        requireClaim(claims, "operation_id", command.operationId().toString());
        requireClaim(claims, "operation_digest", operationDigest(command));
    }

    private static void requireClaim(Claims claims, String name, String expected) {
        String actual = claims.requiredString(name);
        if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8))) {
            throw new TokenValidationException();
        }
    }

    private static String operationDigest(SubmitAttendanceCommand command) {
        try {
            String canonical = command.operationId() + "\n" + command.userId() + "\n" + command.qrPayload();
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 недоступен", exception);
        }
    }
}
