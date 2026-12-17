package com.unibio.identity.adapter.in.grpc;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.unibio.identity.application.model.AuthenticatedUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import javax.crypto.spec.SecretKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

@Component
public class SessionAssertionTokens {
    private final JwtEncoder signer;
    private final NimbusJwtDecoder callers;
    private final Clock clock;

    public SessionAssertionTokens(
            @Value("${unibio.identity.internal.caller-key:bG9jYWwtaWRlbnRpdHktcmVzb2x1dGlvbi1rZXktMzItYnl0ZXM=}") String callerKey,
            @Value("${unibio.identity.internal.assertion-key:bG9jYWwtdXNlci1hc3NlcnRpb24ta2V5LTMyLWJ5dGVz}") String assertionKey,
            Clock clock) {
        this.clock = clock;
        byte[] key = key(callerKey);
        this.signer = new NimbusJwtEncoder(new ImmutableSecret<>(key(assertionKey)));
        this.callers = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256).build();
        callers.setJwtValidator(jwt -> {
            Instant now = Instant.now(clock), issued = jwt.getIssuedAt(), expires = jwt.getExpiresAt();
            boolean valid = "unibio-internal".equals(jwt.getClaimAsString("iss"))
                    && jwt.getAudience() != null && jwt.getAudience().contains("identity-service") && issued != null && expires != null
                    && !issued.isAfter(now) && now.isBefore(expires) && expires.isAfter(issued)
                    && !expires.isAfter(issued.plusSeconds(60));
            return valid ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        });
    }

    public String caller(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.length() > 4096) {
            throw new BadJwtException("Service identity is required");
        }
        String subject = callers.decode(authorization.substring(7)).getSubject();
        if (subject == null || subject.isBlank()) throw new BadJwtException("Service subject is required");
        return subject;
    }

    public String issue(AuthenticatedUser actor, String audience) {
        Instant now = Instant.now(clock);
        Instant expires = actor.session().expiresAt().isBefore(now.plusSeconds(30))
                ? actor.session().expiresAt() : now.plusSeconds(30);
        var claims = JwtClaimsSet.builder().issuer("unibio-identity").subject(actor.user().id().toString())
                .audience(List.of(audience)).issuedAt(now).expiresAt(expires)
                .claim("session_binding", actor.session().tokenHash())
                .claim("session_exp", actor.session().expiresAt().getEpochSecond())
                .claim("university_issuer", actor.externalAccount().issuer())
                .claim("external_subject", actor.externalAccount().externalSubject())
                .claim("source", actor.externalAccount().source().name())
                .claim("roles", actor.user().roles().stream().map(Enum::name).sorted().toList());
        if (actor.session().mfaVerifiedAt() != null) {
            claims.claim("mfa_verified_at", actor.session().mfaVerifiedAt().getEpochSecond());
        }
        return signer.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims.build()))
                .getTokenValue();
    }

    private static byte[] key(String encoded) {
        byte[] key = Base64.getDecoder().decode(encoded);
        if (key.length < 32) throw new IllegalArgumentException("Internal JWT key is too short");
        return key;
    }
}
