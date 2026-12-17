package com.unibio.identity.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record LocalSession(
        String tokenHash,
        UUID userId,
        Instant expiresAt,
        Instant revokedAt,
        Instant mfaVerifiedAt) {

    public LocalSession {
        if (tokenHash == null || !tokenHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("tokenHash must be a SHA-256 hex digest");
        }
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        if (mfaVerifiedAt != null && !mfaVerifiedAt.isBefore(expiresAt)) {
            throw new IllegalArgumentException("MFA must be verified before session expiry");
        }
    }

    public static LocalSession issue(String tokenHash, UUID userId, Instant expiresAt) {
        return issue(tokenHash, userId, expiresAt, null);
    }

    public static LocalSession issue(String tokenHash, UUID userId, Instant expiresAt, Instant mfaVerifiedAt) {
        return new LocalSession(tokenHash, userId, expiresAt, null, mfaVerifiedAt);
    }

    public boolean isUsableAt(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }

    public LocalSession revoke(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        if (revokedAt != null) {
            return this;
        }
        return new LocalSession(tokenHash, userId, expiresAt, now, mfaVerifiedAt);
    }
}
