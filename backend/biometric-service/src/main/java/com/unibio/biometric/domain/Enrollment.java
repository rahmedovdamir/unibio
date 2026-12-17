package com.unibio.biometric.domain;

import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static com.unibio.biometric.domain.BiometricException.Code.*;

public record Enrollment(UUID id, UUID profileId, UUID consentId, String sessionBinding, String idempotencyKey,
                         String challengeHash, UUID versionId, UUID previousVersionId, String state, Instant expiresAt, int failures) {
    public boolean renewal() { return previousVersionId != null; }

    public void requirePending(Actor actor, String actualHash, Instant now) {
        if (!sessionBinding.equals(actor.sessionBinding())) throw new BiometricException(CHALLENGE_INVALID);
        if ("EXPIRED".equals(state) || !now.isBefore(expiresAt)) throw new BiometricException(CHALLENGE_EXPIRED);
        if (!"PENDING_CONFIRMATION".equals(state)) throw new BiometricException(CHALLENGE_CONSUMED);
        if (!MessageDigest.isEqual(challengeHash.getBytes(StandardCharsets.US_ASCII),
                actualHash.getBytes(StandardCharsets.US_ASCII))) throw new BiometricException(CHALLENGE_INVALID);
    }
}
