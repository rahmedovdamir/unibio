package com.unibio.integration.adapter.in.grpc;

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

@GrpcService
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration", name = "mode", havingValue = "mock", matchIfMissing = true)
public class UniversityIdentityGrpcController
        extends UniversityIdentityServiceGrpc.UniversityIdentityServiceImplBase {

    private final StartUniversityLoginUseCase startLogin;
    private final CompleteUniversityLoginUseCase completeLogin;
    private final GetUniversityProfileUseCase getProfile;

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
