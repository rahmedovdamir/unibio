package com.unibio.biometric.adapter.out.crypto;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.unibio.biometric.application.port.DispatchAssertions;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.Verification;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

@Component
public class JwtDispatchAssertions implements DispatchAssertions {
    private final JwtEncoder encoder;
    private final Clock clock;

    public JwtDispatchAssertions(@Value("${biometric.dispatch-key}") String encodedKey, Clock clock) {
        byte[] key = Base64.getDecoder().decode(encodedKey);
        if (key.length < 32) throw new IllegalArgumentException("Dispatch signing key is too short");
        encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        this.clock = clock;
    }
    @Override public String issue(Actor actor, Verification verification, Instant expiresAt) {
        var claims = JwtClaimsSet.builder().issuer("biometric-service").subject(actor.subjectId().toString())
                .audience(List.of("mirea-integration-service")).id(verification.id().toString())
                .issuedAt(Instant.now(clock)).expiresAt(expiresAt).claim("purpose", "attendance.dispatch.intent")
                .claim("environment", actor.source().toLowerCase(java.util.Locale.ROOT)).claim("operation_id", verification.operationId().toString())
                .claim("operation_digest", verification.operationDigest()).claim("session_binding", actor.sessionBinding())
                .claim("template_version", verification.versionId().toString()).claim("consent_id", verification.consentId().toString()).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
