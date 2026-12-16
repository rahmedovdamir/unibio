package com.unibio.integration.domain.model;

import java.net.URI;
import java.util.Objects;

public record UniversityAuthorizationResponse(
        URI redirectUri,
        String authorizationCode,
        String state) {

    public UniversityAuthorizationResponse {
        Objects.requireNonNull(redirectUri, "redirectUri must not be null");
        if (authorizationCode == null || authorizationCode.isBlank()
                || state == null || state.isBlank()) {
            throw new IllegalArgumentException("authorizationCode and state must not be blank");
        }
    }
}
