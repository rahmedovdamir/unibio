package com.unibio.integration.adapter.in.grpc;

import com.unibio.integration.application.port.in.CredentialLoginUseCase;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import com.unibio.integration.grpc.contract.*;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import net.devh.boot.grpc.server.service.GrpcService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.UUID;
import java.util.function.Supplier;

@GrpcService
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration.identity", name = "mode", havingValue = "pulse")
public class PulseIdentityGrpcController extends UniversityIdentityServiceGrpc.UniversityIdentityServiceImplBase {
    private final CredentialLoginUseCase login;
    @Override public void loginWithCredentials(CredentialLoginRequest request, StreamObserver<UniversityLoginResult> observer) {
        result(request.getSupportsSessionBinding(), observer, () -> login.login(request.getAttemptReference(), request.getBrowserBindingHash(), request.getLogin(), request.getPassword()));
    }
    @Override public void completeMfa(MfaConfirmationRequest request, StreamObserver<UniversityLoginResult> observer) {
        result(request.getSupportsSessionBinding(), observer, () -> login.completeMfa(request.getAttemptReference(), request.getBrowserBindingHash(), request.getCode()));
    }
    private void result(boolean binding, StreamObserver<UniversityLoginResult> observer, Supplier<CredentialLoginUseCase.LoginResult> call) {
        if (!binding) { observer.onError(Status.FAILED_PRECONDITION.withDescription("Bind support required").asRuntimeException()); return; }
        try {
            var value = call.get();
            var response = UniversityLoginResult.newBuilder().setExpiresAtUnix(value.expiresAt().getEpochSecond())
                    .setStatus(switch (value.status()) {
                        case AUTHENTICATED -> UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_AUTHENTICATED;
                        case CHALLENGE_REQUIRED -> UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_CHALLENGE_REQUIRED;
                        case REQUIRED_ACTION -> UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_REQUIRED_ACTION;
                        case FAILED -> UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_FAILED;
                    });
            if (value.authenticated()) response.setIssuer(value.issuer()).setExternalSubject(value.externalSubject())
                    .setDisplayName(value.profile().displayName()).setPendingReference(value.pendingReference().toString())
                    .setSource(UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_PULSE);
            observer.onNext(response.build()); observer.onCompleted();
        } catch (UniversityIdentityException | IllegalArgumentException rejected) {
            observer.onError(Status.UNAUTHENTICATED.withDescription("LOGIN_REJECTED").asRuntimeException());
        } catch (RuntimeException unavailable) {
            observer.onError(Status.UNAVAILABLE.withDescription("LOGIN_UNAVAILABLE").asRuntimeException());
        }
    }
    @Override public void bindExternalSession(BindExternalSessionRequest request, StreamObserver<BindExternalSessionReceipt> observer) {
        try {
            if (request.getSource() != UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_PULSE) throw new UniversityIdentityException();
            var receipt = login.bind(new CredentialLoginUseCase.Bind(uuid(request.getPendingReference()), request.getAttemptHash(),
                    request.getBrowserBindingHash(), request.getIssuer(), request.getExternalSubject(), uuid(request.getUserId()), request.getGeneration()));
            observer.onNext(BindExternalSessionReceipt.newBuilder().setReceiptId(receipt.id().toString()).setUserId(receipt.userId().toString())
                    .setPendingReference(receipt.pendingReference().toString()).setGeneration(receipt.generation())
                    .setExpiresAtUnix(receipt.expiresAt().getEpochSecond()).build()); observer.onCompleted();
        } catch (UniversityIdentityException | IllegalArgumentException rejected) {
            observer.onError(Status.PERMISSION_DENIED.withDescription("BIND_REJECTED").asRuntimeException());
        } catch (RuntimeException unavailable) {
            observer.onError(Status.UNAVAILABLE.withDescription("BIND_UNAVAILABLE").asRuntimeException());
        }
    }
    private static UUID uuid(String input) {
        UUID value = UUID.fromString(input);
        if (!value.toString().equals(input)) throw new UniversityIdentityException();
        return value;
    }
}
