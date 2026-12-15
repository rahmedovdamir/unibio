package com.unibio.integration.domain.model;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class ExternalSession {

    private final UUID userId;
    private final Instant expiresAt;
    private final Map<String, String> credentials;

    public ExternalSession(UUID userId, Instant expiresAt, Map<String, String> credentials) {
        this.userId = Objects.requireNonNull(userId, "userId must not be null");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        this.credentials = Map.copyOf(Objects.requireNonNull(credentials, "credentials must not be null"));
    }

    public UUID userId() {
        return userId;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public Map<String, String> credentials() {
        return credentials;
    }

    public boolean isExpired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    @Override
    public String toString() {
        return "ExternalSession[userId=%s, expiresAt=%s, credentials=REDACTED]".formatted(userId, expiresAt);
    }
}
