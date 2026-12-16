package com.unibio.attendance.domain;

import java.time.Instant;
import java.util.UUID;

public record Actor(UUID subjectId, String sessionBinding, Instant authorizationExpiresAt, String source, String sessionToken) {
    @Override public String toString() { return "Actor[REDACTED]"; }
}
