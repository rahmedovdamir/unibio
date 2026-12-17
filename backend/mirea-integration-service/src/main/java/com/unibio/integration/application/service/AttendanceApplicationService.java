package com.unibio.integration.application.service;

import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.application.port.in.SubmitAttendanceUseCase;
import com.unibio.integration.application.port.out.UniversityAttendancePort;
import com.unibio.integration.application.port.out.DispatchAuthorizationPort;
import com.unibio.integration.application.port.out.DispatchAuthorizationPort.Intent;
import com.unibio.integration.application.port.out.DispatchAuthorizationPort.Decision;
import com.unibio.integration.application.port.out.UpstreamOperationRepository;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.domain.model.AttendanceOperationDigest;
import com.unibio.integration.domain.model.AttendanceResultCode;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.domain.model.UpstreamOperation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Slf4j
@Service
@RequiredArgsConstructor
public class AttendanceApplicationService implements SubmitAttendanceUseCase {
    @org.springframework.beans.factory.annotation.Value("${unibio.integration.mode:pulse}")
    private String mode = "pulse";

    private final UniversityAttendancePort universityAttendance;
    private final UpstreamOperationRepository operations;
    private final DispatchAuthorizationPort authorization;
    private final java.time.Clock clock;

    private AttendanceDispatchResult dispatch(SubmitAttendanceCommand command) {
        // Только после финальной проверки разрешения. Учебный код не отправляем в вуз.
        if (AttendanceQrValidationService.DEMO_QR.equals(command.qrPayload())) {
            return AttendanceDispatchResult.confirmed(IntegrationSource.INTEGRATION,
                    AttendanceQrValidationService.DEMO_QR, "Демо-лекция");
        }
        return universityAttendance.submit(command);
    }

    @Override
    public AttendanceDispatchResult submit(SubmitAttendanceCommand command, Intent intent) {
        String digest = AttendanceOperationDigest.of(command.operationId(), command.userId(), command.qrPayload());
        if (intent == null || !command.userId().equals(intent.subjectId()) || !command.operationId().equals(intent.operationId())
                || !digest.equals(intent.digest()) || !mode.equals(intent.environment())) {
            throw new IllegalArgumentException("Dispatch intent does not match");
        }
        var existing = operations.findById(command.operationId());
        if (existing.isPresent()) {
            existing.get().requireSameRequest(command.userId(), digest);
            return existing.get().toResult();
        }

        UpstreamOperation operation = UpstreamOperation.dispatching(
                command.operationId(), command.userId(), digest, clock.instant());
        if (!operations.start(operation)) {
            return operations.findById(command.operationId())
                    .map(found -> {
                        found.requireSameRequest(command.userId(), digest);
                        return found.toResult();
                    })
                    .orElseGet(() -> AttendanceDispatchResult.unknown(
                            IntegrationSource.INTEGRATION,
                            AttendanceResultCode.OPERATION_IN_PROGRESS,
                            "Операция уже выполняется или требует сверки"));
        }

        AttendanceDispatchResult result;
        try {
            Decision decision = authorization.authorize(intent);
            result = switch (decision) {
                case AUTHORIZED -> clock.instant().isBefore(intent.expiresAt()) ? dispatch(command)
                        : AttendanceDispatchResult.rejected(IntegrationSource.INTEGRATION,
                                AttendanceResultCode.AUTH_REQUIRED, "Срок разрешения истёк до начала вызова");
                case DENIED -> AttendanceDispatchResult.rejected(IntegrationSource.INTEGRATION,
                        AttendanceResultCode.AUTH_REQUIRED, "Действующее разрешение отсутствует");
                case UNKNOWN -> AttendanceDispatchResult.unknown(IntegrationSource.INTEGRATION, AttendanceResultCode.UNKNOWN,
                        "Результат авторизации неизвестен. Повтор записи запрещён");
            };
        } catch (Exception exception) {
            log.error(
                    "Ошибка интеграции посещаемости: operationId={}, type={}",
                    command.operationId(),
                    exception.getClass().getSimpleName());
            result = AttendanceDispatchResult.unknown(
                    IntegrationSource.INTEGRATION,
                    AttendanceResultCode.UNKNOWN,
                    "Результат отметки неизвестен. Автоматический повтор запрещён");
        }
        return operations.complete(operation.complete(result, clock.instant())).toResult();
    }
}
