package com.unibio.biometric.domain;

public final class BiometricException extends RuntimeException {
    public enum Code {
        AUTH_REQUIRED, STEP_UP_REQUIRED, BATCH_FORBIDDEN, IDENTITY_SOURCE_UNSUPPORTED, NO_CONSENT, INVALID_CONSENT, NOT_FOUND,
        ALREADY_ACTIVE, ENROLLMENT_IN_PROGRESS, IDEMPOTENCY_CONFLICT, CHALLENGE_INVALID,
        CHALLENGE_EXPIRED, CHALLENGE_CONSUMED, PHOTO_UNAVAILABLE, QUALITY_REJECTED,
        SOURCE_MISMATCH, MODEL_MISMATCH, DEPENDENCY_UNAVAILABLE, INVALID_CAPTURE, RATE_LIMITED,
        INVALID_OPERATION, PROFILE_REQUIRED, PROFILE_VERSION_CONFLICT
    }
    private final Code code;
    public BiometricException(Code code) {
        super(code.name(), null, false, false);
        this.code = code;
    }
    public Code code() { return code; }
}
