package com.unibio.biometric.adapter.in.grpc;

import com.unibio.biometric.application.VerificationService;
import com.unibio.biometric.application.port.SessionIdentityPort;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.verification.grpc.contract.ChallengeResponse;
import com.unibio.verification.grpc.contract.ConsumeGrantRequest;
import com.unibio.verification.grpc.contract.ConsumeGrantResponse;
import com.unibio.verification.grpc.contract.CreateChallengeRequest;
import com.unibio.verification.grpc.contract.VerificationServiceGrpc;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

@Component
@RequiredArgsConstructor
public class VerificationGrpcController extends VerificationServiceGrpc.VerificationServiceImplBase {
    private final VerificationService service;
    private final SessionIdentityPort identity;

    @Override public void createChallenge(CreateChallengeRequest request, StreamObserver<ChallengeResponse> observer) {
        respond(observer, () -> {
            var result = service.create(actor(request.getSessionToken()), UUID.fromString(request.getOperationId()),
                    request.getOperationDigest(), Instant.ofEpochSecond(request.getExpiresAtUnix()));
            return ChallengeResponse.newBuilder().setVerificationId(result.id().toString()).setState(result.state())
                    .setChallenge(result.challenge() == null ? "" : result.challenge())
                    .setExpiresAtUnix(result.expiresAt().getEpochSecond()).setSource(result.source()).build();
        });
    }
    @Override public void consumeGrant(ConsumeGrantRequest request, StreamObserver<ConsumeGrantResponse> observer) {
        respond(observer, () -> {
            var result = service.consume(actor(request.getSessionToken()), UUID.fromString(request.getVerificationId()),
                    request.getGrantRef(), UUID.fromString(request.getOperationId()), request.getOperationDigest());
            return ConsumeGrantResponse.newBuilder().setDispatchAssertion(result.assertion())
                    .setExpiresAtUnix(result.expiresAt().getEpochSecond()).build();
        });
    }
    private Actor actor(String token) {
        if (!token.matches("[A-Za-z0-9_-]{43}")) throw new BiometricException(BiometricException.Code.AUTH_REQUIRED);
        return identity.resolve(token).orElseThrow(() -> new BiometricException(BiometricException.Code.AUTH_REQUIRED));
    }
    private static <T> void respond(StreamObserver<T> observer, Supplier<T> operation) {
        try { observer.onNext(operation.get()); observer.onCompleted(); }
        catch (BiometricException exception) {
            Status status = switch (exception.code()) {
                case AUTH_REQUIRED -> Status.UNAUTHENTICATED;
                case IDENTITY_SOURCE_UNSUPPORTED, NO_CONSENT -> Status.PERMISSION_DENIED;
                case NOT_FOUND -> Status.NOT_FOUND;
                case DEPENDENCY_UNAVAILABLE -> Status.UNAVAILABLE;
                case RATE_LIMITED -> Status.RESOURCE_EXHAUSTED;
                case INVALID_OPERATION, INVALID_CAPTURE, CHALLENGE_INVALID -> Status.INVALID_ARGUMENT;
                default -> Status.FAILED_PRECONDITION;
            };
            observer.onError(status.withDescription(exception.code().name()).asRuntimeException());
        } catch (IllegalArgumentException | java.time.DateTimeException exception) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("INVALID_REQUEST").asRuntimeException());
        } catch (RuntimeException exception) {
            observer.onError(Status.INTERNAL.withDescription("INTERNAL_ERROR").asRuntimeException());
        }
    }
}
