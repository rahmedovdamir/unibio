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
import java.util.UUID;
import com.unibio.integration.grpc.contract.BindExternalSessionRequest;
import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
public class UniversityIdentityGrpcAdapter implements UniversityIdentityPort {

    private final UniversityIdentityServiceGrpc.UniversityIdentityServiceBlockingStub stub;
    private final IntegrationGrpcClientProperties properties;

    @Override
    public CredentialResult login(String reference, String bindingHash, String login, String password) {
        try {
            return credentialResult(credentialStub().loginWithCredentials(
                    CredentialLoginRequest.newBuilder()
                            .setSupportsSessionBinding(true).setAttemptReference(reference).setBrowserBindingHash(bindingHash)
                            .setLogin(login).setPassword(password).build()));
        } catch (StatusRuntimeException exception) {
            throw translate(exception);
        }
    }

    @Override
    public CredentialResult completeMfa(String reference, String bindingHash, String code) {
        try {
            return credentialResult(credentialStub().completeMfa(
                    MfaConfirmationRequest.newBuilder()
                            .setSupportsSessionBinding(true).setAttemptReference(reference).setBrowserBindingHash(bindingHash).setCode(code).build()));
        } catch (StatusRuntimeException exception) {
            throw translate(exception);
        }
    }

    private CredentialResult credentialResult(UniversityLoginResult result) {
        try {
            Instant expires = Instant.ofEpochSecond(result.getExpiresAtUnix());
            LoginStatus status = switch (result.getStatus()) {
                case UNIVERSITY_LOGIN_STATUS_CHALLENGE_REQUIRED -> LoginStatus.CHALLENGE_REQUIRED;
                case UNIVERSITY_LOGIN_STATUS_REQUIRED_ACTION -> LoginStatus.REQUIRED_ACTION;
                case UNIVERSITY_LOGIN_STATUS_FAILED -> LoginStatus.FAILED;
                case UNIVERSITY_LOGIN_STATUS_AUTHENTICATED -> LoginStatus.AUTHENTICATED;
                default -> throw new ExternalAuthenticationException();
            };
            if (status != LoginStatus.AUTHENTICATED) {
                if (!result.getPendingReference().isEmpty() || result.getVerifiedMockMfa()
                        || !result.getIssuer().isEmpty() || !result.getExternalSubject().isEmpty()
                        || !result.getDisplayName().isEmpty()
                        || result.getSource() != UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_UNSPECIFIED) {
                    throw new ExternalAuthenticationException();
                }
                return new CredentialResult(status, expires, null, null, null, false);
            }
            var source = toDomain(result.getSource());
            boolean pulse = source == IdentitySource.PULSE;
            if (pulse != "urn:unibio:provider:pulse".equals(result.getIssuer())
                    || (pulse && result.getVerifiedMockMfa())) throw new ExternalAuthenticationException();
            return new CredentialResult(status, expires,
                    new VerifiedIdentity(result.getIssuer(), result.getExternalSubject(), "credential-login", source),
                    new VerifiedProfile(result.getDisplayName(), source),
                    uuid(result.getPendingReference()), result.getVerifiedMockMfa());
        } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
            throw new ExternalAuthenticationException();
        }
    }

    @Override
    public BindReceipt bind(Bind command) {
        try {
            var receipt = stub().bindExternalSession(BindExternalSessionRequest.newBuilder()
                    .setSource("urn:unibio:provider:pulse".equals(command.issuer())
                            ? UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_PULSE : UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK)
                    .setPendingReference(command.pendingReference().toString())
                    .setAttemptHash(command.attemptHash()).setBrowserBindingHash(command.bindingHash())
                    .setIssuer(command.issuer()).setExternalSubject(command.subject())
                    .setUserId(command.userId().toString()).setGeneration(command.generation()).build());
            return new BindReceipt(uuid(receipt.getReceiptId()), uuid(receipt.getUserId()), receipt.getGeneration(),
                    uuid(receipt.getPendingReference()), Instant.ofEpochSecond(receipt.getExpiresAtUnix()));
        } catch (StatusRuntimeException exception) {
            throw translate(exception);
        } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
            throw new ExternalAuthenticationException();
        }
    }

    private static UUID uuid(String input) {
        UUID value = UUID.fromString(input);
        if (!value.toString().equals(input)) throw new ExternalAuthenticationException();
        return value;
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

    private UniversityIdentityServiceGrpc.UniversityIdentityServiceBlockingStub credentialStub() {
        return stub.withDeadlineAfter(properties.getCredentialDeadline().toMillis(), TimeUnit.MILLISECONDS);
    }

    private UniversityIdentityServiceGrpc.UniversityIdentityServiceBlockingStub stub() {
        return stub.withDeadlineAfter(properties.getDeadline().toMillis(), TimeUnit.MILLISECONDS);
    }

    private IdentitySource toDomain(UniversityIdentitySource source) {
        if (source == UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK) {
            return IdentitySource.MOCK;
        }
        if (source == UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_PULSE && "pulse".equals(properties.getAuthMode())) {
            return IdentitySource.PULSE;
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
