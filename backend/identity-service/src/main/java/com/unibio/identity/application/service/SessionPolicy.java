package com.unibio.identity.application.service;

import java.time.Duration;
import java.util.Objects;

public record SessionPolicy(Duration tokenTtl) {

    public SessionPolicy {
        Objects.requireNonNull(tokenTtl, "tokenTtl must not be null");
        if (tokenTtl.isNegative() || tokenTtl.isZero()) {
            throw new IllegalArgumentException("tokenTtl must be positive");
        }
    }
}
