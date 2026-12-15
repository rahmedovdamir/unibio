package com.unibio.integration.domain.model;

import java.util.Objects;

public record AttendanceDispatchResult(
        AttendanceDispatchStatus status,
        IntegrationSource source,
        AttendanceResultCode code,
        String receipt,
        String message) {

    public AttendanceDispatchResult {
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(code, "code must not be null");
    }

    public static AttendanceDispatchResult confirmed(IntegrationSource source, String receipt, String message) {
        return new AttendanceDispatchResult(
                AttendanceDispatchStatus.CONFIRMED,
                source,
                AttendanceResultCode.CONFIRMED,
                receipt,
                message);
    }

    public static AttendanceDispatchResult rejected(
            IntegrationSource source, AttendanceResultCode code, String message) {
        return new AttendanceDispatchResult(AttendanceDispatchStatus.REJECTED, source, code, null, message);
    }

    public static AttendanceDispatchResult unknown(
            IntegrationSource source, AttendanceResultCode code, String message) {
        return new AttendanceDispatchResult(AttendanceDispatchStatus.UNKNOWN, source, code, null, message);
    }
}

