package com.unibio.integration.application.port.out;

import com.unibio.integration.domain.model.AttendanceQrToken;

public interface AttendanceQrParserPort {
    AttendanceQrToken parse(String qrPayload);
}
