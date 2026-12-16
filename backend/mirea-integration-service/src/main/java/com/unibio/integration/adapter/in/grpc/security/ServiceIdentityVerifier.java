package com.unibio.integration.adapter.in.grpc.security;

import com.unibio.integration.adapter.in.grpc.security.HmacJwtVerifier.TokenValidationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
public class ServiceIdentityVerifier {

    private final GrpcSecurityProperties.ServiceIdentity properties;
    private final HmacJwtVerifier tokens;

    @Autowired
    public ServiceIdentityVerifier(GrpcSecurityProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public ServiceIdentityVerifier(GrpcSecurityProperties properties, Clock clock) {
        this.properties = properties.getServiceIdentity();
        this.tokens = new HmacJwtVerifier(this.properties.getSigningKey(), clock);
    }

    String authenticate(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new TokenValidationException();
        }
        String token = authorization.substring(7);
        return tokens.verify(
                token,
                properties.getIssuer(),
                properties.getAudience(),
                properties.getMaxTokenTtl()).requiredString("sub");
    }

    boolean isAllowed(String identity) {
        return properties.getSubject().equals(identity);
    }

    boolean isBiometricAllowed(String identity) {
        return "biometric-service".equals(identity);
    }

    boolean isIdentityAllowed(String identity) {
        return properties.getIdentitySubject().equals(identity);
    }
}
