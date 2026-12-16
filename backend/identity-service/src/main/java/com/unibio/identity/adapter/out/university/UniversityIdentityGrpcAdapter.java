package com.unibio.identity.adapter.out.university;

import com.unibio.identity.application.exception.ExternalAuthenticationException;
import com.unibio.identity.application.exception.IntegrationUnavailableException;
import com.unibio.identity.application.model.VerifiedIdentity;
import com.unibio.identity.application.model.VerifiedProfile;
import com.unibio.identity.application.port.out.UniversityIdentityPort;
import com.unibio.identity.domain.model.IdentitySource;
import com.unibio.integration.grpc.contract.CompleteLoginRequest;
import com.unibio.integration.grpc.contract.CompleteLoginResponse;
import com.unibio.integration.grpc.contract.GetVerifiedProfileRequest;
import com.unibio.integration.grpc.contract.GetVerifiedProfileResponse;
import com.unibio.integration.grpc.contract.StartLoginRequest;
import com.unibio.integration.grpc.contract.StartLoginResponse;
import com.unibio.integration.grpc.contract.UniversityIdentityServiceGrpc;
import com.unibio.integration.grpc.contract.UniversityIdentitySource;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
public class UniversityIdentityGrpcAdapter implements UniversityIdentityPort {

    private final UniversityIdentityServiceGrpc.UniversityIdentityServiceBlockingStub stub;
    private final IntegrationGrpcClientProperties properties;

    @Override
    public ExternalLoginStart start(StartExternalLoginCommand command) {
        try {
            StartLoginResponse response = stub()
                    .startLogin(StartLoginRequest.newBuilder()
                            .setState(command.state())
                            .setRedirectUri(command.redirectUri().toString())
                            .build());
            return new ExternalLoginStart(
                    response.getAuthorizationUrl(), Instant.ofEpochSecond(response.getExpiresAtUnix()));
        } catch (StatusRuntimeException exception) {
            throw translate(exception);
        }
    }

    @Override
    public VerifiedIdentity complete(CompleteExternalLoginCommand command) {
        try {
            CompleteLoginResponse response = stub()
                    .completeLogin(CompleteLoginRequest.newBuilder()
                            .setAuthorizationCode(command.authorizationCode())
                            .setState(command.state())
                            .setRedirectUri(command.redirectUri().toString())
                            .build());
            return new VerifiedIdentity(
                    response.getIssuer(),
                    response.getExternalSubject(),
                    response.getProfileReference(),
                    toDomain(response.getSource()));
        } catch (StatusRuntimeException exception) {
            throw translate(exception);
        }
    }

    @Override
    public VerifiedProfile getProfile(GetExternalProfileQuery query) {
        try {
            GetVerifiedProfileResponse response = stub()
                    .getVerifiedProfile(GetVerifiedProfileRequest.newBuilder()
                            .setProfileReference(query.profileReference())
                            .setIssuer(query.issuer())
                            .setExternalSubject(query.externalSubject())
                            .build());
            return new VerifiedProfile(response.getDisplayName(), toDomain(response.getSource()));
        } catch (StatusRuntimeException exception) {
            throw translate(exception);
        }
    }

    private UniversityIdentityServiceGrpc.UniversityIdentityServiceBlockingStub stub() {
        return stub.withDeadlineAfter(properties.getDeadline().toMillis(), TimeUnit.MILLISECONDS);
    }

    private IdentitySource toDomain(UniversityIdentitySource source) {
        if (source == UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK) {
            return IdentitySource.MOCK;
        }
        throw new ExternalAuthenticationException();
    }

    private RuntimeException translate(StatusRuntimeException exception) {
        Status.Code code = exception.getStatus().getCode();
        if (code == Status.Code.UNAVAILABLE || code == Status.Code.DEADLINE_EXCEEDED) {
            return new IntegrationUnavailableException();
        }
        return new ExternalAuthenticationException();
    }
}
