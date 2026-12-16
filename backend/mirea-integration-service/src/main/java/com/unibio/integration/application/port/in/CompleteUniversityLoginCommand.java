package com.unibio.integration.application.port.in;

import java.net.URI;
import java.util.Objects;

public record CompleteUniversityLoginCommand(
        String authorizationCode,
        String state,
        URI redirectUri) {

    public CompleteUniversityLoginCommand {
        if (authorizationCode == null || authorizationCode.isBlank()
                || state == null || state.isBlank()) {
            throw new IllegalArgumentException("authorizationCode and state must not be blank");
        }
        Objects.requireNonNull(redirectUri, "redirectUri must not be null");
    }
}
