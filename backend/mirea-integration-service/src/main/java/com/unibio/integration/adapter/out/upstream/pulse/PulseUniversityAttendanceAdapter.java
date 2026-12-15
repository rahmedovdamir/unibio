package com.unibio.integration.adapter.out.upstream.pulse;

import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.application.port.out.ExternalSessionRepository;
import com.unibio.integration.application.port.out.UniversityAttendancePort;
import com.unibio.integration.domain.exception.InvalidQrCodeException;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.domain.model.AttendanceQrToken;
import com.unibio.integration.domain.model.AttendanceResultCode;
import com.unibio.integration.domain.model.ExternalSession;
import com.unibio.integration.domain.model.IntegrationSource;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration", name = "mode", havingValue = "pulse")
public class PulseUniversityAttendanceAdapter implements UniversityAttendancePort {

    private final PulseQrParser qrParser;
    private final PulseAttendanceClient pulseClient;
    private final ExternalSessionRepository sessions;

    @Override
    public AttendanceDispatchResult submit(SubmitAttendanceCommand command) {
        AttendanceQrToken token;
        try {
            token = qrParser.parse(command.qrPayload());
        } catch (InvalidQrCodeException exception) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE, AttendanceResultCode.INVALID_QR, exception.getMessage());
        }

        ExternalSession session = sessions.findByUserId(command.userId()).orElse(null);
        if (session == null) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.AUTH_REQUIRED,
                    "Университетская сессия не найдена. Требуется вход");
        }
        if (session.isExpired(Instant.now()) || !hasPulseCookie(session)) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.SESSION_EXPIRED,
                    "Сессия МИРЭА истекла. Требуется повторный вход");
        }
        return pulseClient.selfApprove(token, session);
    }

    private boolean hasPulseCookie(ExternalSession session) {
        return hasCredential(session, "Pulse.Auth.Cookie") || hasCredential(session, ".AspNetCore.Cookies");
    }

    private boolean hasCredential(ExternalSession session, String name) {
        String value = session.credentials().get(name);
        return value != null && !value.isBlank();
    }
}

