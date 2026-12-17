package com.unibio.integration.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface DispatchAuthorizationPort {
    Decision authorize(Intent intent);

    // Связанные поля из проверенного намерения Biometric, не из тела запроса.
    record Intent(UUID verificationId, UUID subjectId, UUID operationId,
                  String digest, String sessionBinding, UUID versionId, UUID consentId, String environment,
                  Instant expiresAt) {
        @Override public String toString() { return "DispatchIntent[REDACTED]"; }
    }
    enum Decision { AUTHORIZED, DENIED, UNKNOWN }
}
