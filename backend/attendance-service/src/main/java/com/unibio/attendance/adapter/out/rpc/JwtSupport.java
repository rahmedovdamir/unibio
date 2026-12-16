package com.unibio.attendance.adapter.out.rpc;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import javax.crypto.spec.SecretKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

final class JwtSupport {
    private JwtSupport() {}
    static JwtEncoder encoder(String key) { return new NimbusJwtEncoder(new ImmutableSecret<>(key(key))); }
    static String serviceIdentity(JwtEncoder encoder, String audience, Clock clock) {
        Instant now = Instant.now(clock);
        var claims = JwtClaimsSet.builder().issuer("unibio-internal").subject("attendance-service")
                .audience(List.of(audience)).issuedAt(now).expiresAt(now.plusSeconds(60)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
    static JwtDecoder userAssertions(String encodedKey, Clock clock) {
        var decoder = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key(encodedKey), "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(jwt -> {
            Instant now = Instant.now(clock), issued = jwt.getIssuedAt(), expires = jwt.getExpiresAt();
            boolean valid = "unibio-identity".equals(jwt.getClaimAsString("iss"))
                    && jwt.getAudience() != null && jwt.getAudience().contains("attendance-service") && issued != null && expires != null
                    && !issued.isAfter(now) && now.isBefore(expires) && expires.isAfter(issued)
                    && !expires.isAfter(issued.plusSeconds(30));
            return valid ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        });
        return decoder;
    }
    private static byte[] key(String encoded) {
        byte[] key = Base64.getDecoder().decode(encoded);
        if (key.length < 32) throw new IllegalArgumentException("Internal JWT key is too short");
        return key;
    }
}
