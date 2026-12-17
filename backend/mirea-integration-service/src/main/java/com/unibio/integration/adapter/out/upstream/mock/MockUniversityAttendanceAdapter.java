package com.unibio.integration.adapter.out.upstream.mock;

import com.unibio.integration.adapter.out.upstream.pulse.PulseQrParser;
import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.application.port.out.UniversityAttendancePort;
import com.unibio.integration.domain.exception.InvalidQrCodeException;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.domain.model.AttendanceOperationDigest;
import com.unibio.integration.domain.model.AttendanceResultCode;
import com.unibio.integration.domain.model.IntegrationSource;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration", name = "mode", havingValue = "mock", matchIfMissing = true)
public class MockUniversityAttendanceAdapter implements UniversityAttendancePort {

    private final PulseQrParser qrParser;
    private final JdbcTemplate receipts;

    @Override
    public AttendanceDispatchResult submit(SubmitAttendanceCommand command) {
        try {
            qrParser.parse(command.qrPayload());
        } catch (InvalidQrCodeException exception) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.MOCK, AttendanceResultCode.INVALID_QR, exception.getMessage());
        }
        String digest = AttendanceOperationDigest.of(command.operationId(), command.userId(), command.qrPayload());
        receipts.update("""
                INSERT INTO mock_attendance_receipts (operation_id, user_id, request_digest, receipt)
                VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, command.operationId(), command.userId(), digest, "mock-" + command.operationId());
        return lookup(command.operationId(), command.userId(), digest).orElseThrow();
    }

    @Override public Optional<AttendanceDispatchResult> lookup(UUID operationId, UUID userId, String requestDigest) {
        return receipts.query("""
                SELECT receipt FROM mock_attendance_receipts
                WHERE operation_id = ? AND user_id = ? AND request_digest = ?
                """, (rs, row) -> AttendanceDispatchResult.confirmed(IntegrationSource.MOCK,
                        rs.getString("receipt"), "Тестовая отметка подтверждена mock-адаптером"),
                operationId, userId, requestDigest).stream().findFirst();
    }
}

