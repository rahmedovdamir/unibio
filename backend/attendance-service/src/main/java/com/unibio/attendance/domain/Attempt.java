package com.unibio.attendance.domain;

import java.time.Instant;
import java.util.UUID;

public record Attempt(UUID id, UUID subjectId, String sessionBinding, String keyHash, String operationDigest,
                      String qrFingerprint, String state, UUID verificationId, Instant expiresAt,
                      String code, String receipt, Instant confirmedAt) {
    @Override public String toString() { return "Attempt[id=" + id + ", state=" + state + "]"; }
}
