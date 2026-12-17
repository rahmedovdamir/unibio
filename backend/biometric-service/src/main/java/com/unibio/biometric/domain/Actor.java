package com.unibio.biometric.domain;

import java.time.Instant;
import java.util.UUID;
import java.util.Set;

public record Actor(UUID subjectId, String sessionBinding, Instant authorizationExpiresAt,
                    String universityIssuer, String externalSubject, String source, Instant mfaVerifiedAt, Set<String> roles) {
    public Actor {
        roles = Set.copyOf(roles);
    }

    public Actor(UUID subjectId, String sessionBinding, Instant authorizationExpiresAt,
                 String universityIssuer, String externalSubject, String source, Instant mfaVerifiedAt) {
        this(subjectId, sessionBinding, authorizationExpiresAt, universityIssuer, externalSubject, source, mfaVerifiedAt, Set.of());
    }
    public Actor(UUID subjectId, String sessionBinding, Instant authorizationExpiresAt,
                 String universityIssuer, String externalSubject, String source) {
        this(subjectId, sessionBinding, authorizationExpiresAt, universityIssuer, externalSubject, source, null);
    }

    @Override public String toString() { return "Actor[identity=REDACTED]"; }
}
