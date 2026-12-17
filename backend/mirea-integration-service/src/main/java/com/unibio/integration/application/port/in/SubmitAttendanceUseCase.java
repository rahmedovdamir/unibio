package com.unibio.integration.application.port.in;

import com.unibio.integration.domain.model.AttendanceDispatchResult;

public interface SubmitAttendanceUseCase {

    AttendanceDispatchResult submit(SubmitAttendanceCommand command,
                                    com.unibio.integration.application.port.out.DispatchAuthorizationPort.Intent intent);
}
