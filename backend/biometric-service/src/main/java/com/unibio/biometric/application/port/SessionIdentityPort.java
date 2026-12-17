package com.unibio.biometric.application.port;

import com.unibio.biometric.domain.Actor;
import java.util.Optional;

public interface SessionIdentityPort {
    Optional<Actor> resolve(String sessionToken);
    boolean permitsDispatch(java.util.UUID subjectId, String binding);
}
