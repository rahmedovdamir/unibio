package com.unibio.biometric.application;

import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;

import java.time.Instant;

import static com.unibio.biometric.domain.BiometricException.Code.*;

final class OperatorAccess {
    private OperatorAccess() {}

    static void requireMockAdmin(Actor actor, Instant now) {
        if (actor == null || !now.isBefore(actor.authorizationExpiresAt())) throw new BiometricException(AUTH_REQUIRED);
        if (!"MOCK".equals(actor.source()) || !actor.roles().contains("ADMIN")) throw new BiometricException(BATCH_FORBIDDEN);
        Instant verified = actor.mfaVerifiedAt();
        if (verified == null || verified.isAfter(now) || !now.isBefore(verified.plusSeconds(300))) {
            throw new BiometricException(STEP_UP_REQUIRED);
        }
    }
}
