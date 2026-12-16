package com.unibio.biometric.domain;

import java.time.Instant;
import java.util.UUID;

public record Verification(UUID id, UUID profileId, UUID consentId, UUID versionId, UUID operationId,
                           String operationDigest, String sessionBinding, String challengeHash,
                           String grantHash, String state, Instant expiresAt, Instant grantExpiresAt, int failures) {
    @Override public String toString() { return "Verification[id=" + id + ", state=" + state + "]"; }
}
