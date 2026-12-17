package com.unibio.identity.application.port.in;

import com.unibio.identity.application.model.AuthenticatedUser;

import java.util.Optional;

public interface ResolveSessionUseCase {

    Optional<AuthenticatedUser> resolve(String sessionToken);
    boolean permitsDispatch(java.util.UUID subjectId, String binding);
}
