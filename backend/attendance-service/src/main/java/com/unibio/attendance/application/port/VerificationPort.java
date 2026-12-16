package com.unibio.attendance.application.port;

import com.unibio.attendance.domain.Actor;
import com.unibio.attendance.domain.Attempt;
import java.time.Instant;
import java.util.UUID;

public interface VerificationPort {
    Challenge create(Actor actor, Attempt attempt);
    Dispatch consume(Actor actor, Attempt attempt, String grantRef);
    record Challenge(UUID id, String challenge, String state, Instant expiresAt) {
        @Override public String toString() { return "Challenge[REDACTED]"; }
    }
    record Dispatch(String assertion, Instant expiresAt) {
        @Override public String toString() { return "Dispatch[REDACTED]"; }
    }
}
