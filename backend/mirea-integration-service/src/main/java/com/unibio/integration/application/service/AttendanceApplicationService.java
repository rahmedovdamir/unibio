package com.unibio.integration.application.service;

import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.application.port.in.SubmitAttendanceUseCase;
import com.unibio.integration.application.port.out.UniversityAttendancePort;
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

    private final UniversityAttendancePort universityAttendance;
    private final UpstreamOperationRepository operations;

    @Override
    public AttendanceDispatchResult submit(SubmitAttendanceCommand command) {
        String digest = AttendanceOperationDigest.of(command.operationId(), command.userId(), command.qrPayload());
        var existing = operations.findById(command.operationId());
        if (existing.isPresent()) {
            existing.get().requireSameRequest(command.userId(), digest);
            return existing.get().toResult();
        }

        UpstreamOperation operation = UpstreamOperation.dispatching(
                command.operationId(), command.userId(), digest, Instant.now());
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
            result = universityAttendance.submit(command);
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
        return operations.complete(operation.complete(result, Instant.now())).toResult();
    }
}

