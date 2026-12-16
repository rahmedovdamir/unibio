package com.unibio.identity.application.model;

import com.unibio.identity.domain.model.IdentitySource;

import java.util.Objects;

public record VerifiedIdentity(
        String issuer,
        String externalSubject,
        String profileReference,
        IdentitySource source) {

    public VerifiedIdentity {
        if (issuer == null || issuer.isBlank() || externalSubject == null || externalSubject.isBlank()
                || profileReference == null || profileReference.isBlank()) {
            throw new IllegalArgumentException("Verified identity fields must not be blank");
        }
        Objects.requireNonNull(source, "source must not be null");
    }
}
