package com.unibio.biometric.domain;

import java.time.Instant;
import java.util.UUID;

public record Consent(UUID id, UUID subjectId, String policyVersion, String documentHash,
                      String evidenceReference, Instant grantedAt, Instant expiresAt, Instant revokedAt) {
    public boolean validAt(Instant now) { return revokedAt == null && now.isBefore(expiresAt); }
    public String stateAt(Instant now) {
        return revokedAt != null ? "REVOKED" : now.isBefore(expiresAt) ? "VALID" : "EXPIRED";
    }
}
