package com.unibio.integration.adapter.out.upstream.mock;

import com.unibio.integration.adapter.out.upstream.pulse.PulseQrParser;
import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.application.port.out.UniversityAttendancePort;
import com.unibio.integration.domain.exception.InvalidQrCodeException;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.domain.model.AttendanceResultCode;
import com.unibio.integration.domain.model.IntegrationSource;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration", name = "mode", havingValue = "mock", matchIfMissing = true)
public class MockUniversityAttendanceAdapter implements UniversityAttendancePort {

    private final PulseQrParser qrParser;

    @Override
    public AttendanceDispatchResult submit(SubmitAttendanceCommand command) {
        try {
            qrParser.parse(command.qrPayload());
        } catch (InvalidQrCodeException exception) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.MOCK, AttendanceResultCode.INVALID_QR, exception.getMessage());
        }
        return AttendanceDispatchResult.confirmed(
                IntegrationSource.MOCK,
                "mock-" + command.operationId(),
                "Тестовая отметка подтверждена mock-адаптером");
    }
}

