package com.unibio.biometric.domain;

import java.time.Instant;
import java.util.UUID;

public record Profile(UUID id, UUID subjectId, String state, UUID activeVersionId,
                      UUID pendingEnrollmentId, Instant pendingExpiresAt) {
}
