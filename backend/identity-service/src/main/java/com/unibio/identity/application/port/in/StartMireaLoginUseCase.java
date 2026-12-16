package com.unibio.identity.application.port.in;

import java.net.URI;
import java.time.Instant;

public interface StartMireaLoginUseCase {

    MireaLoginStart start();

    record MireaLoginStart(String browserBinding, URI authorizationUri, Instant expiresAt) {
    }
}
