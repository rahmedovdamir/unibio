package com.unibio.integration.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record UpstreamOperation(
        UUID operationId,
        UUID userId,
        String requestDigest,
        UpstreamOperationState state,
        IntegrationSource source,
        AttendanceResultCode resultCode,
        String externalReceipt,
        String message,
        Instant updatedAt) {

    public static UpstreamOperation dispatching(UUID operationId, UUID userId, String requestDigest, Instant now) {
        return new UpstreamOperation(
                operationId,
                userId,
                requestDigest,
                UpstreamOperationState.DISPATCHING,
                IntegrationSource.INTEGRATION,
                AttendanceResultCode.OPERATION_IN_PROGRESS,
                null,
                "Операция уже выполняется или требует сверки",
                now);
    }

    public UpstreamOperation complete(AttendanceDispatchResult result, Instant now) {
        UpstreamOperationState newState = switch (result.status()) {
            case CONFIRMED -> UpstreamOperationState.CONFIRMED;
            case REJECTED -> UpstreamOperationState.REJECTED;
            case UNKNOWN -> UpstreamOperationState.UNKNOWN;
        };
        return new UpstreamOperation(
                operationId,
                userId,
                requestDigest,
                newState,
                result.source(),
                result.code(),
                result.receipt(),
                result.message(),
                now);
    }

    public AttendanceDispatchResult toResult() {
        if (state == UpstreamOperationState.DISPATCHING) {
            return AttendanceDispatchResult.unknown(
                    IntegrationSource.INTEGRATION,
                    AttendanceResultCode.OPERATION_IN_PROGRESS,
                    "Предыдущая операция ещё выполняется или требует сверки");
        }
        return new AttendanceDispatchResult(
                AttendanceDispatchStatus.valueOf(state.name()),
                source,
                resultCode,
                externalReceipt,
                message);
    }

    public void requireSameRequest(UUID requestedUserId, String requestedDigest) {
        if (!Objects.equals(userId, requestedUserId) || requestDigest == null
                || !requestDigest.equals(requestedDigest)) {
            throw new IllegalArgumentException("Идентификатор операции уже используется для другого запроса");
        }
    }
}

