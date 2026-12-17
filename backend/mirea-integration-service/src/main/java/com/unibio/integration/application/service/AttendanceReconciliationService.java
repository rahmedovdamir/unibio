package com.unibio.integration.application.service;

import com.unibio.integration.application.port.out.UniversityAttendancePort;
import com.unibio.integration.application.port.out.UpstreamOperationRepository;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.domain.model.AttendanceResultCode;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.domain.model.UpstreamOperationState;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AttendanceReconciliationService {
    private final UniversityAttendancePort university;
    private final UpstreamOperationRepository operations;

    public AttendanceDispatchResult lookup(UUID operationId, UUID userId, String digest) {
        var existing = operations.findById(operationId).orElse(null);
        var unknown = AttendanceDispatchResult.unknown(IntegrationSource.INTEGRATION, AttendanceResultCode.UNKNOWN,
                "Подтверждённый результат пока отсутствует");
        if (existing == null) return unknown;
        existing.requireSameRequest(userId, digest);
        if ((existing.source() == IntegrationSource.MOCK || existing.source() == IntegrationSource.PULSE) && (existing.state() == UpstreamOperationState.CONFIRMED
                || existing.state() == UpstreamOperationState.REJECTED)) return existing.toResult();
        if (existing.source() == IntegrationSource.INTEGRATION && existing.state() == UpstreamOperationState.CONFIRMED
                && AttendanceQrValidationService.DEMO_QR.equals(existing.externalReceipt())) return existing.toResult();
        // Локальный отказ до сетевого вызова — достаточное доказательство, что записи не было.
        if (existing.source() == IntegrationSource.INTEGRATION && existing.state() == UpstreamOperationState.REJECTED
                && existing.resultCode() == AttendanceResultCode.AUTH_REQUIRED) return existing.toResult();
        // Не повторяем отправку. Для Pulse разрешённый read-only протокол пока неизвестен.
        return university.lookup(operationId, userId, digest).orElse(unknown);
    }
}
