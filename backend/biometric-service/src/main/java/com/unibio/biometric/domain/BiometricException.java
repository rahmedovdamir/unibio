package com.unibio.biometric.domain;

public final class BiometricException extends RuntimeException {
    public enum Code {
        AUTH_REQUIRED, IDENTITY_SOURCE_UNSUPPORTED, NO_CONSENT, INVALID_CONSENT, NOT_FOUND,
        ALREADY_ACTIVE, ENROLLMENT_IN_PROGRESS, IDEMPOTENCY_CONFLICT, CHALLENGE_INVALID,
        CHALLENGE_EXPIRED, CHALLENGE_CONSUMED, PHOTO_UNAVAILABLE, QUALITY_REJECTED,
        SOURCE_MISMATCH, MODEL_MISMATCH, DEPENDENCY_UNAVAILABLE, INVALID_CAPTURE, RATE_LIMITED
    }
    private final Code code;
    public BiometricException(Code code) {
        super(code.name(), null, false, false);
        this.code = code;
    }
    public Code code() { return code; }
}
