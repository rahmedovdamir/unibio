package com.unibio.integration.domain.model;

import java.util.Objects;

public record VerifiedUniversityIdentity(
        String issuer,
        String externalSubject,
        String profileReference,
        IntegrationSource source) {

    public VerifiedUniversityIdentity {
        issuer = requireText(issuer, "issuer");
        externalSubject = requireText(externalSubject, "externalSubject");
        profileReference = requireText(profileReference, "profileReference");
        Objects.requireNonNull(source, "source must not be null");
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
