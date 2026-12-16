package com.unibio.identity.domain.exception;

public class LoginAttemptValidationException extends RuntimeException {

    private final Reason reason;

    public LoginAttemptValidationException(Reason reason) {
        super("Login attempt validation failed", null, false, false);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public enum Reason {
        UNKNOWN_STATE,
        EXPIRED_STATE,
        REPLAYED_STATE,
        BROWSER_BINDING_MISMATCH
    }
}
