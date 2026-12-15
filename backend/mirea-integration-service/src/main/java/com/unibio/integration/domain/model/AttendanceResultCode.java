package com.unibio.integration.domain.model;

public enum AttendanceResultCode {
    CONFIRMED,
    INVALID_QR,
    AUTH_REQUIRED,
    SESSION_EXPIRED,
    ATTENDANCE_NOT_OPEN,
    RATE_LIMITED,
    UPSTREAM_REJECTED,
    UPSTREAM_UNAVAILABLE,
    OPERATION_IN_PROGRESS,
    UNKNOWN
}

