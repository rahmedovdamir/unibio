package com.unibio.attendance.application.port;

import com.unibio.attendance.domain.Attempt;

public interface UniversityAttendancePort {
    String validateQr(String qrPayload);
    Result submit(Attempt attempt, String qrPayload, String assertion);
    record Result(String state, String code, String receipt) {}
}
