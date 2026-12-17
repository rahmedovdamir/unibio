package com.unibio.integration.adapter.in.grpc;

import com.unibio.integration.adapter.in.grpc.security.DispatchAssertionVerifier;
import com.unibio.integration.adapter.in.grpc.security.HmacJwtVerifier.TokenValidationException;
import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.application.service.AttendanceReconciliationService;
import com.unibio.integration.grpc.contract.GetAttendanceResultRequest;

import java.util.UUID;
import com.unibio.integration.application.port.in.SubmitAttendanceUseCase;
import com.unibio.integration.application.port.in.ValidateAttendanceQrUseCase;
import com.unibio.integration.domain.exception.InvalidQrCodeException;
import com.unibio.integration.grpc.contract.ValidateAttendanceQrRequest;
import com.unibio.integration.grpc.contract.ValidateAttendanceQrResponse;
import com.unibio.integration.grpc.contract.SubmitAttendanceRequest;
import com.unibio.integration.grpc.contract.SubmitAttendanceResponse;
import com.unibio.integration.grpc.contract.UniversityIntegrationServiceGrpc;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.devh.boot.grpc.server.service.GrpcService;

@Slf4j
@GrpcService
@RequiredArgsConstructor
public class UniversityIntegrationGrpcController
        extends UniversityIntegrationServiceGrpc.UniversityIntegrationServiceImplBase {

    private final SubmitAttendanceUseCase submitAttendance;
    private final DispatchAssertionVerifier dispatchAssertions;
    private final ValidateAttendanceQrUseCase qrValidation;
    private final AttendanceReconciliationService reconciliation;

    @Override public void getAttendanceResult(GetAttendanceResultRequest request,
                                               StreamObserver<SubmitAttendanceResponse> observer) {
        try {
            var operationId = UUID.fromString(request.getOperationId());
            var userId = UUID.fromString(request.getUserId());
            if (!operationId.toString().equals(request.getOperationId()) || !userId.toString().equals(request.getUserId())
                    || !request.getOperationDigest().matches("[A-Za-z0-9_-]{43}")) {
                throw new IllegalArgumentException();
            }
            observer.onNext(AttendanceGrpcMapper.toProto(operationId,
                    reconciliation.lookup(operationId, userId, request.getOperationDigest())));
            observer.onCompleted();
        } catch (IllegalArgumentException exception) {
            observer.onError(Status.FAILED_PRECONDITION.withDescription("OPERATION_NOT_AVAILABLE").asRuntimeException());
        } catch (RuntimeException exception) {
            observer.onError(Status.UNAVAILABLE.withDescription("RESULT_LOOKUP_UNAVAILABLE").asRuntimeException());
        }
    }

    @Override public void validateAttendanceQr(ValidateAttendanceQrRequest request,
                                               StreamObserver<ValidateAttendanceQrResponse> observer) {
        try {
            observer.onNext(ValidateAttendanceQrResponse.newBuilder()
                    .setQrFingerprint(qrValidation.fingerprint(request.getQrPayload())).build());
            observer.onCompleted();
        } catch (InvalidQrCodeException exception) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("INVALID_QR_FORMAT").asRuntimeException());
        } catch (RuntimeException exception) {
            observer.onError(Status.INTERNAL.withDescription("QR_VALIDATION_UNAVAILABLE").asRuntimeException());
        }
    }

    @Override
    public void submitAttendance(
            SubmitAttendanceRequest request,
            StreamObserver<SubmitAttendanceResponse> responseObserver) {
        SubmitAttendanceCommand command;
        try {
            command = AttendanceGrpcMapper.toCommand(request);
        } catch (IllegalArgumentException exception) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription(exception.getMessage())
                    .asRuntimeException());
            return;
        }

        com.unibio.integration.application.port.out.DispatchAuthorizationPort.Intent intent;
        try {
            intent = dispatchAssertions.verify(request.getDispatchAssertion(), command);
        } catch (TokenValidationException exception) {
            responseObserver.onError(Status.PERMISSION_DENIED
                    .withDescription("dispatch_assertion отсутствует или недействителен")
                    .asRuntimeException());
            return;
        }

        try {
            SubmitAttendanceResponse response = AttendanceGrpcMapper.toProto(
                    command.operationId(), submitAttendance.submit(command, intent));
            responseObserver.onNext(response);
            responseObserver.onCompleted();
        } catch (IllegalArgumentException exception) {
            responseObserver.onError(Status.FAILED_PRECONDITION
                    .withDescription("Операция конфликтует с существующей операцией")
                    .asRuntimeException());
        } catch (Exception exception) {
            log.error(
                    "Ошибка gRPC SubmitAttendance: operationId={}, type={}",
                    command.operationId(),
                    exception.getClass().getSimpleName());
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Не удалось обработать операцию")
                    .asRuntimeException());
        }
    }
}
