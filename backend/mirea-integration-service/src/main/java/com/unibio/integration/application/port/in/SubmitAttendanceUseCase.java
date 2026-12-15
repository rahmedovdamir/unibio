package com.unibio.integration.application.port.in;

import com.unibio.integration.domain.model.AttendanceDispatchResult;

public interface SubmitAttendanceUseCase {

    AttendanceDispatchResult submit(SubmitAttendanceCommand command);
}

