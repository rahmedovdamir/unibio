package com.unibio.identity.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface AccountConsentRepository {
    void record(String attemptHash, String version, String documentHash, Instant acceptedAt, Instant expiresAt);
    void bind(String attemptHash, UUID userId);
    void revoke(UUID userId);
}
