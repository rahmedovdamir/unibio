package com.unibio.identity.application.service;

import com.unibio.identity.application.exception.ExternalAuthenticationException;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;

public record LoginFlowPolicy(
        URI redirectUri,
        URI frontendSuccessUri,
        Set<URI> allowedAuthorizationEndpoints,
        Duration attemptTtl) {

    public LoginFlowPolicy {
        Objects.requireNonNull(redirectUri, "redirectUri must not be null");
        Objects.requireNonNull(frontendSuccessUri, "frontendSuccessUri must not be null");
        Objects.requireNonNull(attemptTtl, "attemptTtl must not be null");
        if (allowedAuthorizationEndpoints == null || allowedAuthorizationEndpoints.isEmpty()) {
            throw new IllegalArgumentException("At least one authorization endpoint is required");
        }
        allowedAuthorizationEndpoints = Set.copyOf(allowedAuthorizationEndpoints);
        if (attemptTtl.isNegative() || attemptTtl.isZero()) {
            throw new IllegalArgumentException("attemptTtl must be positive");
        }
    }

    public URI verifyAuthorizationUrl(String value) {
        try {
            if (value == null || value.isBlank()) {
                throw new ExternalAuthenticationException();
            }
            URI candidate = URI.create(value);
            boolean allowed = allowedAuthorizationEndpoints.stream().anyMatch(endpoint ->
                    Objects.equals(endpoint.getScheme(), candidate.getScheme())
                            && Objects.equals(endpoint.getHost(), candidate.getHost())
                            && endpoint.getPort() == candidate.getPort()
                            && Objects.equals(endpoint.getPath(), candidate.getPath())
                            && candidate.getUserInfo() == null
                            && candidate.getFragment() == null);
            if (!allowed) {
                throw new ExternalAuthenticationException();
            }
            return candidate;
        } catch (IllegalArgumentException exception) {
            throw new ExternalAuthenticationException();
        }
    }
}
