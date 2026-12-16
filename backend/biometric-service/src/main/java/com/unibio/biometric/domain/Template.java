package com.unibio.biometric.domain;

import java.time.Instant;
import java.util.UUID;

public record Template(UUID id, UUID profileId, UUID consentId, String modelVersion, String padModelVersion, int dimension,
                       String source, ProtectedTemplate material, String state, Instant expiresAt) {
    public record ProtectedTemplate(byte[] ciphertext, byte[] wrappedDek, byte[] nonce, String keyVersion) {
        @Override public String toString() { return "ProtectedTemplate[REDACTED]"; }
    }
}
