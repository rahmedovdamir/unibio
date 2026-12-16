package com.unibio.attendance.domain;

public final class AttendanceException extends RuntimeException {
    public enum Code {
        AUTH_REQUIRED, FORBIDDEN, NOT_FOUND, INVALID_REQUEST, INVALID_QR_FORMAT, IDEMPOTENCY_CONFLICT,
        RATE_LIMITED, UNRESOLVED_OPERATION, DEPENDENCY_UNAVAILABLE, GRANT_REJECTED, CONSENT_REQUIRED
    }
    private final Code code;
    public AttendanceException(Code code) { super(code.name(), null, false, false); this.code = code; }
    public Code code() { return code; }
}
