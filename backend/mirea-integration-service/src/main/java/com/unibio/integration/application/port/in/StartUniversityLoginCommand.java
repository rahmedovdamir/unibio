package com.unibio.integration.application.port.in;

import java.net.URI;
import java.util.Objects;

public record StartUniversityLoginCommand(String state, URI redirectUri) {

    public StartUniversityLoginCommand {
        if (state == null || state.isBlank()) {
            throw new IllegalArgumentException("state must not be blank");
        }
        Objects.requireNonNull(redirectUri, "redirectUri must not be null");
    }
}
