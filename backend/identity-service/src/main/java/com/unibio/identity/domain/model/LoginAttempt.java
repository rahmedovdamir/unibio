package com.unibio.identity.domain.model;

import com.unibio.identity.domain.exception.LoginAttemptValidationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Objects;

import static com.unibio.identity.domain.exception.LoginAttemptValidationException.Reason.BROWSER_BINDING_MISMATCH;
import static com.unibio.identity.domain.exception.LoginAttemptValidationException.Reason.EXPIRED_STATE;
import static com.unibio.identity.domain.exception.LoginAttemptValidationException.Reason.REPLAYED_STATE;

public record LoginAttempt(
        String stateHash,
        String browserBindingHash,
        String redirectUri,
        Instant expiresAt,
        Instant consumedAt) {

    public LoginAttempt {
        stateHash = requireHash(stateHash, "stateHash");
        browserBindingHash = requireHash(browserBindingHash, "browserBindingHash");
        if (redirectUri == null || redirectUri.isBlank() || redirectUri.length() > 1_000) {
            throw new IllegalArgumentException("redirectUri has an invalid length");
        }
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }

    public static LoginAttempt create(
            String stateHash,
            String browserBindingHash,
            String redirectUri,
            Instant expiresAt) {
        return new LoginAttempt(stateHash, browserBindingHash, redirectUri, expiresAt, null);
    }

    public LoginAttempt consume(String actualBrowserBindingHash, String actualRedirectUri, Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        if (consumedAt != null) {
            throw new LoginAttemptValidationException(REPLAYED_STATE);
        }
        if (!now.isBefore(expiresAt)) {
            throw new LoginAttemptValidationException(EXPIRED_STATE);
        }
        boolean bindingMatches = MessageDigest.isEqual(
                browserBindingHash.getBytes(StandardCharsets.UTF_8),
                actualBrowserBindingHash.getBytes(StandardCharsets.UTF_8));
        if (!bindingMatches || !redirectUri.equals(actualRedirectUri)) {
            throw new LoginAttemptValidationException(BROWSER_BINDING_MISMATCH);
        }
        return new LoginAttempt(stateHash, browserBindingHash, redirectUri, expiresAt, now);
    }

    private static String requireHash(String value, String name) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(name + " must be a SHA-256 hex digest");
        }
        return value;
    }
}
