package com.unibio.integration.domain.model;

import java.time.Instant;
import java.util.Objects;

public record UniversityLoginStart(String authorizationUrl, Instant expiresAt) {

    public UniversityLoginStart {
        if (authorizationUrl == null || authorizationUrl.isBlank()) {
            throw new IllegalArgumentException("authorizationUrl must not be blank");
        }
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }
}
