package com.unibio.integration.adapter.in.grpc;

import com.unibio.integration.application.port.in.CredentialLoginUseCase;
import com.unibio.integration.grpc.contract.CredentialLoginRequest;
import com.unibio.integration.grpc.contract.BindExternalSessionRequest;
import com.unibio.integration.grpc.contract.BindExternalSessionReceipt;
import com.unibio.integration.grpc.contract.MfaConfirmationRequest;
import com.unibio.integration.grpc.contract.UniversityIdentitySource;
import com.unibio.integration.grpc.contract.UniversityLoginResult;
import com.unibio.integration.grpc.contract.UniversityLoginStatus;
import com.unibio.integration.application.port.in.CompleteUniversityLoginUseCase;
import com.unibio.integration.application.port.in.GetUniversityProfileUseCase;
import com.unibio.integration.application.port.in.StartUniversityLoginUseCase;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import com.unibio.integration.grpc.contract.CompleteLoginRequest;
import com.unibio.integration.grpc.contract.CompleteLoginResponse;
import com.unibio.integration.grpc.contract.GetVerifiedProfileRequest;
import com.unibio.integration.grpc.contract.GetVerifiedProfileResponse;
import com.unibio.integration.grpc.contract.StartLoginRequest;
import com.unibio.integration.grpc.contract.StartLoginResponse;
import com.unibio.integration.grpc.contract.UniversityIdentityServiceGrpc;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import net.devh.boot.grpc.server.service.GrpcService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.UUID;
import java.util.function.Supplier;

@GrpcService
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration.identity", name = "mode", havingValue = "mock", matchIfMissing = true)
public class UniversityIdentityGrpcController
        extends UniversityIdentityServiceGrpc.UniversityIdentityServiceImplBase {

    private final StartUniversityLoginUseCase startLogin;
    private final CredentialLoginUseCase credentialLogin;
    private final CompleteUniversityLoginUseCase completeLogin;
    private final GetUniversityProfileUseCase getProfile;

    @Override
    public void loginWithCredentials(
            CredentialLoginRequest request,
            StreamObserver<UniversityLoginResult> observer) {
        if (!request.getSupportsSessionBinding()) {
            observer.onError(Status.FAILED_PRECONDITION.withDescription("Bind support required").asRuntimeException());
            return;
        }
        credentialResult(observer, () -> credentialLogin.login(request.getAttemptReference(),
                request.getBrowserBindingHash(), request.getLogin(), request.getPassword()));
    }

    @Override
    public void completeMfa(
            MfaConfirmationRequest request,
            StreamObserver<UniversityLoginResult> observer) {
        if (!request.getSupportsSessionBinding()) {
            observer.onError(Status.FAILED_PRECONDITION.withDescription("Bind support required").asRuntimeException());
            return;
        }
        credentialResult(observer, () -> credentialLogin.completeMfa(request.getAttemptReference(),
                request.getBrowserBindingHash(), request.getCode()));
    }

    @Override
    public void bindExternalSession(BindExternalSessionRequest request,
                                    StreamObserver<BindExternalSessionReceipt> observer) {
        try {
            if (request.getSource() != UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK) {
                throw new UniversityIdentityException();
            }
            var bound = credentialLogin.bind(new CredentialLoginUseCase.Bind(
                    uuid(request.getPendingReference()), request.getAttemptHash(), request.getBrowserBindingHash(),
                    request.getIssuer(), request.getExternalSubject(), uuid(request.getUserId()), request.getGeneration()));
            observer.onNext(BindExternalSessionReceipt.newBuilder()
                    .setReceiptId(bound.id().toString()).setUserId(bound.userId().toString())
                    .setGeneration(bound.generation()).setPendingReference(bound.pendingReference().toString())
                    .setExpiresAtUnix(bound.expiresAt().getEpochSecond()).build());
            observer.onCompleted();
        } catch (IllegalArgumentException | UniversityIdentityException invalid) {
            observer.onError(Status.PERMISSION_DENIED.withDescription("Bind rejected").asRuntimeException());
        } catch (Exception failure) {
            observer.onError(Status.INTERNAL.withDescription("Bind unavailable").asRuntimeException());
        }
    }

    private static UUID uuid(String input) {
        UUID value = UUID.fromString(input);
        if (!value.toString().equals(input)) throw new UniversityIdentityException();
        return value;
    }

    private void credentialResult(
            StreamObserver<UniversityLoginResult> observer,
            Supplier<CredentialLoginUseCase.LoginResult> call) {
        try {
            var result = call.get();
            var builder = UniversityLoginResult.newBuilder()
                    .setStatus(switch (result.status()) {
                        case AUTHENTICATED -> UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_AUTHENTICATED;
                        case REQUIRED_ACTION -> UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_REQUIRED_ACTION;
                        case CHALLENGE_REQUIRED -> UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_CHALLENGE_REQUIRED;
                        case FAILED -> UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_FAILED;
                    })
                    .setExpiresAtUnix(result.expiresAt().getEpochSecond());
            if (result.authenticated()) {
                if (result.profile() == null || result.pendingReference() == null
                        || result.profile().source() != com.unibio.integration.domain.model.IntegrationSource.MOCK
                        || "urn:unibio:provider:pulse".equalsIgnoreCase(result.issuer())) {
                    throw new UniversityIdentityException();
                }
                builder.setIssuer(result.issuer()).setExternalSubject(result.externalSubject())
                        .setDisplayName(result.profile().displayName())
                        .setPendingReference(result.pendingReference().toString())
                        .setVerifiedMockMfa(result.verifiedMockMfa())
                        .setSource(UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK);
            }
            observer.onNext(builder.build());
            observer.onCompleted();
        } catch (UniversityIdentityException | IllegalArgumentException exception) {
            observer.onError(Status.UNAUTHENTICATED.withDescription("Login could not be verified").asRuntimeException());
        } catch (Exception exception) {
            observer.onError(Status.INTERNAL.withDescription("Login could not be completed").asRuntimeException());
        }
    }

    @Override
    public void startLogin(StartLoginRequest request, StreamObserver<StartLoginResponse> responseObserver) {
        try {
            responseObserver.onNext(UniversityIdentityGrpcMapper.toProto(
                    startLogin.start(UniversityIdentityGrpcMapper.toCommand(request))));
            responseObserver.onCompleted();
        } catch (Exception exception) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("Параметры mock login недействительны")
                    .asRuntimeException());
        }
    }

    @Override
    public void completeLogin(
            CompleteLoginRequest request,
            StreamObserver<CompleteLoginResponse> responseObserver) {
        try {
            responseObserver.onNext(UniversityIdentityGrpcMapper.toProto(
                    completeLogin.complete(UniversityIdentityGrpcMapper.toCommand(request))));
            responseObserver.onCompleted();
        } catch (UniversityIdentityException exception) {
            responseObserver.onError(Status.PERMISSION_DENIED
                    .withDescription("Authorization response недействителен или уже использован")
                    .asRuntimeException());
        } catch (IllegalArgumentException exception) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("Параметры authorization response недействительны")
                    .asRuntimeException());
        }
    }

    @Override
    public void getVerifiedProfile(
            GetVerifiedProfileRequest request,
            StreamObserver<GetVerifiedProfileResponse> responseObserver) {
        try {
            responseObserver.onNext(UniversityIdentityGrpcMapper.toProto(
                    getProfile.get(UniversityIdentityGrpcMapper.toQuery(request))));
            responseObserver.onCompleted();
        } catch (UniversityIdentityException exception) {
            responseObserver.onError(Status.NOT_FOUND
                    .withDescription("Verified profile reference недействителен")
                    .asRuntimeException());
        } catch (IllegalArgumentException exception) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("Параметры verified profile недействительны")
                    .asRuntimeException());
        }
    }
}
