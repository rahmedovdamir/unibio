package com.unibio.attendance.adapter.out.rpc;

import com.unibio.attendance.application.port.UniversityAttendancePort;
import com.unibio.attendance.application.port.AttemptRepository;
import com.unibio.attendance.domain.Attempt;
import com.unibio.attendance.domain.AttendanceException;
import com.unibio.integration.grpc.contract.AttendanceSource;
import com.unibio.integration.grpc.contract.GetAttendanceResultRequest;
import com.unibio.integration.grpc.contract.SubmitAttendanceRequest;
import com.unibio.integration.grpc.contract.UniversityIntegrationServiceGrpc;
import com.unibio.integration.grpc.contract.ValidateAttendanceQrRequest;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.Optional;
import static com.unibio.attendance.domain.AttendanceException.Code.*;

@Component
@RequiredArgsConstructor
public class UniversityAttendanceGrpcAdapter implements UniversityAttendancePort {
    private final UniversityIntegrationServiceGrpc.UniversityIntegrationServiceBlockingStub stub;
    @Override public String validateQr(String qrPayload) {
        try {
            String fingerprint = stub.withDeadlineAfter(2, TimeUnit.SECONDS)
                    .validateAttendanceQr(ValidateAttendanceQrRequest.newBuilder().setQrPayload(qrPayload).build()).getQrFingerprint();
            if (!fingerprint.matches("[0-9a-f]{64}")) throw new AttendanceException(DEPENDENCY_UNAVAILABLE);
            return fingerprint;
        } catch (StatusRuntimeException exception) {
            throw new AttendanceException(exception.getStatus().getCode() == Status.Code.INVALID_ARGUMENT ? INVALID_QR_FORMAT : DEPENDENCY_UNAVAILABLE);
        }
    }
    @Override public Result submit(Attempt attempt, String qrPayload, String assertion) {
        try {
            var response = stub.withDeadlineAfter(5, TimeUnit.SECONDS).submitAttendance(SubmitAttendanceRequest.newBuilder()
                    .setOperationId(attempt.id().toString()).setUserId(attempt.subjectId().toString())
                    .setQrPayload(qrPayload).setDispatchAssertion(assertion).build());
            if (!response.getOperationId().equals(attempt.id().toString())) return unknown();
            String code = response.getResultCode().name().replace("ATTENDANCE_RESULT_CODE_", "");
            return switch (response.getStatus()) {
                case ATTENDANCE_DISPATCH_STATUS_CONFIRMED -> response.getSource() == AttendanceSource.ATTENDANCE_SOURCE_MOCK
                        && response.hasReceipt() && !response.getReceipt().isBlank() && response.getReceipt().length() <= 512
                        ? new Result("CONFIRMED", "CONFIRMED", response.getReceipt()) : unknown();
                case ATTENDANCE_DISPATCH_STATUS_REJECTED -> new Result("REJECTED", code, null);
                default -> unknown();
            };
        } catch (StatusRuntimeException exception) { return unknown(); }
    }
    @Override public Optional<Result> lookup(AttemptRepository.Reconciliation request) {
        try {
            var response = stub.withDeadlineAfter(2, TimeUnit.SECONDS).getAttendanceResult(GetAttendanceResultRequest.newBuilder()
                    .setOperationId(request.id().toString()).setUserId(request.subjectId().toString())
                    .setOperationDigest(request.operationDigest()).build());
            if (!response.getOperationId().equals(request.id().toString())) return Optional.empty();
            if (response.getSource() == AttendanceSource.ATTENDANCE_SOURCE_INTEGRATION
                    && response.getStatus() == com.unibio.integration.grpc.contract.AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_REJECTED
                    && response.getResultCode() == com.unibio.integration.grpc.contract.AttendanceResultCode.ATTENDANCE_RESULT_CODE_AUTH_REQUIRED
                    && !response.hasReceipt()) return Optional.of(new Result("REJECTED", "AUTH_REQUIRED", null));
            if (response.getSource() != AttendanceSource.ATTENDANCE_SOURCE_MOCK) return Optional.empty();
            return switch (response.getStatus()) {
                case ATTENDANCE_DISPATCH_STATUS_CONFIRMED -> response.hasReceipt() && !response.getReceipt().isBlank()
                        && response.getReceipt().length() <= 512
                        ? Optional.of(new Result("CONFIRMED", "CONFIRMED", response.getReceipt())) : Optional.empty();
                case ATTENDANCE_DISPATCH_STATUS_REJECTED -> switch (response.getResultCode()) {
                    case ATTENDANCE_RESULT_CODE_INVALID_QR -> Optional.of(new Result("REJECTED", "INVALID_QR", null));
                    case ATTENDANCE_RESULT_CODE_UPSTREAM_REJECTED -> Optional.of(new Result("REJECTED", "UPSTREAM_REJECTED", null));
                    default -> Optional.empty();
                };
                default -> Optional.empty();
            };
        } catch (StatusRuntimeException exception) { return Optional.empty(); }
    }

    private static Result unknown() { return new Result("UNKNOWN", "DISPATCH_UNKNOWN", null); }
}
