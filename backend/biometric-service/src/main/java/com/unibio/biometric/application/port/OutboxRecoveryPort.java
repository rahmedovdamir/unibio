package com.unibio.biometric.application.port;

import java.time.Instant;
import java.util.UUID;

public interface OutboxRecoveryPort {
    boolean redrive(UUID eventId, UUID operator, Instant now);
}
