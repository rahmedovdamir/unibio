package com.unibio.identity.application.model;

import com.unibio.identity.domain.model.IdentitySource;

import java.util.Objects;

public record VerifiedProfile(String displayName, IdentitySource source) {

    public VerifiedProfile {
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("displayName must not be blank");
        }
        Objects.requireNonNull(source, "source must not be null");
    }
}
