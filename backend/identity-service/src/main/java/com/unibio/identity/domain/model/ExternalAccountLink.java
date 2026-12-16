package com.unibio.identity.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record ExternalAccountLink(
        String issuer,
        String externalSubject,
        UUID userId,
        Instant linkedAt,
        String displayName,
        IdentitySource source) {

    public ExternalAccountLink {
        issuer = requireText(issuer, "issuer", 200);
        externalSubject = requireText(externalSubject, "externalSubject", 512);
        displayName = requireText(displayName, "displayName", 200);
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(linkedAt, "linkedAt must not be null");
        Objects.requireNonNull(source, "source must not be null");
    }

    public static ExternalAccountLink create(
            String issuer,
            String externalSubject,
            UUID userId,
            Instant linkedAt,
            String displayName,
            IdentitySource source) {
        return new ExternalAccountLink(
                issuer, externalSubject, userId, linkedAt, displayName, source);
    }

    public ExternalAccountLink updateVerifiedProfile(String newDisplayName, IdentitySource newSource) {
        return new ExternalAccountLink(
                issuer, externalSubject, userId, linkedAt, newDisplayName, newSource);
    }

    private static String requireText(String value, String name, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(name + " has an invalid length");
        }
        return value;
    }
}
