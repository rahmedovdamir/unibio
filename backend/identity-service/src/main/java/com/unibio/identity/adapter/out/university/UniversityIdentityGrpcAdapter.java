package com.unibio.identity.adapter.out.university;

import com.unibio.integration.grpc.contract.CredentialLoginRequest;
import com.unibio.integration.grpc.contract.MfaConfirmationRequest;
import com.unibio.integration.grpc.contract.UniversityLoginResult;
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
    public CredentialResult login(String reference, String bindingHash, String login, String password) {
        try {
            return credentialResult(stub().loginWithCredentials(
                    CredentialLoginRequest.newBuilder()
                            .setAttemptReference(reference).setBrowserBindingHash(bindingHash)
                            .setLogin(login).setPassword(password).build()));
        } catch (StatusRuntimeException exception) {
            throw translate(exception);
        }
    }

    @Override
    public CredentialResult completeMfa(String reference, String bindingHash, String code) {
        try {
            return credentialResult(stub().completeMfa(
                    MfaConfirmationRequest.newBuilder()
                            .setAttemptReference(reference).setBrowserBindingHash(bindingHash).setCode(code).build()));
        } catch (StatusRuntimeException exception) {
            throw translate(exception);
        }
    }

    private CredentialResult credentialResult(UniversityLoginResult result) {
        Instant expires = Instant.ofEpochSecond(result.getExpiresAtUnix());
        return switch (result.getStatus()) {
            case UNIVERSITY_LOGIN_STATUS_CHALLENGE_REQUIRED -> new CredentialResult(false, expires, null, null);
            case UNIVERSITY_LOGIN_STATUS_AUTHENTICATED -> new CredentialResult(true, expires,
                    new VerifiedIdentity(result.getIssuer(), result.getExternalSubject(), "credential-login",
                            toDomain(result.getSource())),
                    new VerifiedProfile(result.getDisplayName(), toDomain(result.getSource())));
            default -> throw new ExternalAuthenticationException();
        };
    }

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
