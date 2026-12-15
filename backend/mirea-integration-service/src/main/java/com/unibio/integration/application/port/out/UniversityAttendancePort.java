package com.unibio.integration.application.port.out;

import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.domain.model.AttendanceDispatchResult;

public interface UniversityAttendancePort {

    AttendanceDispatchResult submit(SubmitAttendanceCommand command);
}

