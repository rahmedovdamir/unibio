package com.unibio.integration.adapter.out.upstream.mock;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@ConfigurationProperties(prefix = "unibio.integration.identity.mock")
public class MockUniversityIdentityProperties {

    private URI authorizationEndpoint = URI.create("http://localhost:8082/mock/sso/authorize");
    private List<URI> allowedRedirectUris = new ArrayList<>(List.of(
            URI.create("http://localhost:8081/api/v1/auth/mirea/callback")));
    private boolean mfaRequired = true;
    private String issuer = "mock.identity.unibio.local";
    private String externalSubject = "mock-student-001";
    private String displayName = "Mock Student";
    public void setIssuer(String issuer) {
        if (issuer == null || issuer.isBlank() || !issuer.equals(issuer.strip())
                || "urn:unibio:provider:pulse".equalsIgnoreCase(issuer)) {
            throw new IllegalArgumentException("Invalid mock issuer");
        }
        this.issuer = issuer;
    }

    private Duration authorizationCodeTtl = Duration.ofMinutes(2);
    private Duration profileReferenceTtl = Duration.ofMinutes(1);
}
