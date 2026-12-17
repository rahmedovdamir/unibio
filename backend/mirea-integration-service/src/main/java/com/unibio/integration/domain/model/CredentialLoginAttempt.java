package com.unibio.integration.domain.model;

import java.time.Instant;

public record CredentialLoginAttempt(
        String referenceHash, String browserBindingHash, String accountHash, String mockTupleHash,
        Instant createdAt, Instant expiresAt, int failures, boolean consumed) {
}
