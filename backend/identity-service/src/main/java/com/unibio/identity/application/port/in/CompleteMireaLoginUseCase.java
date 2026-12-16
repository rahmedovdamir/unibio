package com.unibio.identity.application.port.in;

import java.time.Instant;
import java.util.UUID;

public interface CompleteMireaLoginUseCase {

    MireaLoginCompletion complete(CompleteMireaLoginCommand command);

    record CompleteMireaLoginCommand(String state, String authorizationCode, String browserBinding) {
    }

    record MireaLoginCompletion(String sessionToken, Instant expiresAt, UUID userId) {
    }
}
