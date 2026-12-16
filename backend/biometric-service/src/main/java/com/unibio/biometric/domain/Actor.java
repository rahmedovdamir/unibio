package com.unibio.biometric.domain;

import java.time.Instant;
import java.util.UUID;

public record Actor(UUID subjectId, String sessionBinding, Instant authorizationExpiresAt,
                    String universityIssuer, String externalSubject, String source) {
    @Override public String toString() { return "Actor[identity=REDACTED]"; }
}
