package com.unibio.biometric.application.port;

import com.unibio.biometric.domain.Verification;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

// Изменения выполняются только под блокировкой biometric.profiles соответствующего владельца.
public interface VerificationRepository {
    Optional<Verification> find(UUID profileId, UUID id);
    Optional<Verification> findOperation(UUID profileId, UUID operationId);
    long recentRequests(UUID profileId, Instant since);
    void insert(Verification verification, Instant now);
    void rejected(UUID id, int failures);
    void verified(UUID id, String grantHash, Instant expiresAt);
    void state(UUID id, String state);
    void prepareDispatch(UUID id, Instant expiresAt);
    boolean authorizeDispatch(UUID id, Instant now);
    int expire(Instant now);
}
