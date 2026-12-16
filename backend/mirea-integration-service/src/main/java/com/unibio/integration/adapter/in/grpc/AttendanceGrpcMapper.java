package com.unibio.integration.adapter.in.grpc;

import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.grpc.contract.AttendanceDispatchStatus;
import com.unibio.integration.grpc.contract.AttendanceResultCode;
import com.unibio.integration.grpc.contract.AttendanceSource;
import com.unibio.integration.grpc.contract.SubmitAttendanceRequest;
import com.unibio.integration.grpc.contract.SubmitAttendanceResponse;

import java.util.UUID;

final class AttendanceGrpcMapper {

    private AttendanceGrpcMapper() {
    }

    static SubmitAttendanceCommand toCommand(SubmitAttendanceRequest request) {
        try {
            return new SubmitAttendanceCommand(
                    UUID.fromString(request.getOperationId()),
                    UUID.fromString(request.getUserId()),
                    request.getQrPayload());
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                    "operation_id и user_id должны быть UUID, qr_payload не должен быть пустым");
        }
    }

    static SubmitAttendanceResponse toProto(UUID operationId, AttendanceDispatchResult result) {
        SubmitAttendanceResponse.Builder builder = SubmitAttendanceResponse.newBuilder()
                .setOperationId(operationId.toString())
                .setStatus(toProto(result.status()))
                .setSource(toProto(result.source()))
                .setResultCode(toProto(result.code()));
        if (result.receipt() != null) {
            builder.setReceipt(result.receipt());
        }
        if (result.message() != null) {
            builder.setMessage(result.message());
        }
        return builder.build();
    }

    private static AttendanceDispatchStatus toProto(
            com.unibio.integration.domain.model.AttendanceDispatchStatus status) {
        return switch (status) {
            case CONFIRMED -> AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_CONFIRMED;
            case REJECTED -> AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_REJECTED;
            case UNKNOWN -> AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_UNKNOWN;
        };
    }

    private static AttendanceSource toProto(com.unibio.integration.domain.model.IntegrationSource source) {
        return switch (source) {
            case MOCK -> AttendanceSource.ATTENDANCE_SOURCE_MOCK;
            case PULSE -> AttendanceSource.ATTENDANCE_SOURCE_PULSE;
            case INTEGRATION -> AttendanceSource.ATTENDANCE_SOURCE_INTEGRATION;
        };
    }

    private static AttendanceResultCode toProto(
            com.unibio.integration.domain.model.AttendanceResultCode code) {
        return switch (code) {
            case CONFIRMED -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_CONFIRMED;
            case INVALID_QR -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_INVALID_QR;
            case AUTH_REQUIRED -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_AUTH_REQUIRED;
            case SESSION_EXPIRED -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_SESSION_EXPIRED;
            case ATTENDANCE_NOT_OPEN -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_ATTENDANCE_NOT_OPEN;
            case RATE_LIMITED -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_RATE_LIMITED;
            case UPSTREAM_REJECTED -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_UPSTREAM_REJECTED;
            case UPSTREAM_UNAVAILABLE -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_UPSTREAM_UNAVAILABLE;
            case OPERATION_IN_PROGRESS -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_OPERATION_IN_PROGRESS;
            case UNKNOWN -> AttendanceResultCode.ATTENDANCE_RESULT_CODE_UNKNOWN;
        };
    }
}
