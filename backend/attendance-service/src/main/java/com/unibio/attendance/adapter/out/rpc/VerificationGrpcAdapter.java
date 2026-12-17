package com.unibio.attendance.adapter.out.rpc;

import com.unibio.attendance.application.port.VerificationPort;
import com.unibio.attendance.domain.Actor;
import com.unibio.attendance.domain.Attempt;
import com.unibio.attendance.domain.AttendanceException;
import com.unibio.verification.grpc.contract.ConsumeGrantRequest;
import com.unibio.verification.grpc.contract.CreateChallengeRequest;
import com.unibio.verification.grpc.contract.VerificationServiceGrpc;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static com.unibio.attendance.domain.AttendanceException.Code.*;

@Component
@RequiredArgsConstructor
public class VerificationGrpcAdapter implements VerificationPort {
    private final VerificationServiceGrpc.VerificationServiceBlockingStub stub;
    @Override public Challenge create(Actor actor, Attempt attempt) {
        try {
            var response = stub.withDeadlineAfter(3, TimeUnit.SECONDS).createChallenge(CreateChallengeRequest.newBuilder()
                    .setSessionToken(actor.sessionToken()).setOperationId(attempt.id().toString())
                    .setOperationDigest(attempt.operationDigest()).setExpiresAtUnix(attempt.expiresAt().getEpochSecond()).build());
            if (!actor.source().equals(response.getSource()) || response.getExpiresAtUnix() <= 0) throw new AttendanceException(DEPENDENCY_UNAVAILABLE);
            if ("WAITING_CAPTURE".equals(response.getState()) && !response.getChallenge().matches("[A-Za-z0-9_-]{43}")) throw new AttendanceException(DEPENDENCY_UNAVAILABLE);
            return new Challenge(UUID.fromString(response.getVerificationId()), response.getChallenge(), response.getState(), Instant.ofEpochSecond(response.getExpiresAtUnix()));
        } catch (StatusRuntimeException exception) { throw mapped(exception); }
        catch (IllegalArgumentException exception) { throw new AttendanceException(DEPENDENCY_UNAVAILABLE); }
    }
    @Override public Dispatch consume(Actor actor, Attempt attempt, String grantRef) {
        try {
            var response = stub.withDeadlineAfter(3, TimeUnit.SECONDS).consumeGrant(ConsumeGrantRequest.newBuilder()
                    .setSessionToken(actor.sessionToken()).setVerificationId(attempt.verificationId().toString()).setGrantRef(grantRef)
                    .setOperationId(attempt.id().toString()).setOperationDigest(attempt.operationDigest()).build());
            if (response.getDispatchAssertion().isBlank() || response.getDispatchAssertion().length() > 4096
                    || response.getExpiresAtUnix() <= 0) throw new AttendanceException(DEPENDENCY_UNAVAILABLE);
            return new Dispatch(response.getDispatchAssertion(), Instant.ofEpochSecond(response.getExpiresAtUnix()));
        } catch (StatusRuntimeException exception) { throw mapped(exception); }
    }
    private static AttendanceException mapped(StatusRuntimeException exception) {
        return new AttendanceException(switch (exception.getStatus().getCode()) {
            case UNAUTHENTICATED -> AUTH_REQUIRED;
            case PERMISSION_DENIED -> CONSENT_REQUIRED;
            case FAILED_PRECONDITION, INVALID_ARGUMENT, NOT_FOUND -> GRANT_REJECTED;
            case RESOURCE_EXHAUSTED -> RATE_LIMITED;
            default -> DEPENDENCY_UNAVAILABLE;
        });
    }
}
