package com.unibio.biometric.application.port;

import java.time.Instant;
import java.util.UUID;

public interface BiometricLifecycleEvents {
    enum Type { ACTIVATED, RENEWED, REVOKED, DELETED, ENROLLMENT_REQUESTED }
    boolean enabled();
    void append(UUID profileId, Type type, Instant now);
    void enrollmentRequested(UUID profileId, UUID jobId, Instant now);
}
