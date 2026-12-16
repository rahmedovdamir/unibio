package com.unibio.integration.application.port.in;

public interface ValidateAttendanceQrUseCase {
    String fingerprint(String qrPayload);
}
