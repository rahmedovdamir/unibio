package com.unibio.identity.application.port.in;

import java.time.Instant;

public interface CompleteMireaLoginUseCase {

    MireaLoginCompletion complete(CompleteMireaLoginCommand command);

    record CompleteMireaLoginCommand(String state, String authorizationCode, String browserBinding) {
    }

    record MireaLoginCompletion(String sessionToken, Instant expiresAt) {
    }
}
