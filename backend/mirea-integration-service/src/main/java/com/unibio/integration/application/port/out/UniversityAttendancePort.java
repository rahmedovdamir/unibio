package com.unibio.integration.application.port.out;

import java.util.Optional;
import java.util.UUID;

import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.domain.model.AttendanceDispatchResult;

public interface UniversityAttendancePort {

    AttendanceDispatchResult submit(SubmitAttendanceCommand command);

    default Optional<AttendanceDispatchResult> lookup(UUID operationId, UUID userId, String requestDigest) {
        return Optional.empty();
    }
}

