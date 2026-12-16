package com.unibio.integration.domain.model;

import java.util.Objects;

public record UniversityProfile(String displayName, IntegrationSource source) {

    public UniversityProfile {
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("displayName must not be blank");
        }
        Objects.requireNonNull(source, "source must not be null");
    }
}
