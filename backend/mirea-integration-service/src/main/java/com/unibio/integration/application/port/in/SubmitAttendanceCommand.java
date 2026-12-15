package com.unibio.integration.application.port.in;

import java.util.Objects;
import java.util.UUID;

public record SubmitAttendanceCommand(UUID operationId, UUID userId, String qrPayload) {

    public SubmitAttendanceCommand {
        Objects.requireNonNull(operationId, "operationId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        if (qrPayload == null || qrPayload.isBlank()) {
            throw new IllegalArgumentException("qrPayload must not be blank");
        }
    }

    @Override
    public String toString() {
        return "SubmitAttendanceCommand[operationId=%s, userId=%s, qrPayload=REDACTED]"
                .formatted(operationId, userId);
    }
}

