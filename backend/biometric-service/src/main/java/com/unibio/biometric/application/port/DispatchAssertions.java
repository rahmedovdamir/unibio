package com.unibio.biometric.application.port;

import java.time.Instant;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.Verification;

public interface DispatchAssertions {
    String issue(Actor actor, Verification verification, Instant expiresAt);
}
