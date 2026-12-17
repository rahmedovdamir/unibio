package com.unibio.identity.application.port.out;

import com.unibio.identity.application.model.VerifiedIdentity;
import com.unibio.identity.application.model.VerifiedProfile;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

public interface UniversityIdentityPort {

    CredentialResult login(String reference, String bindingHash, String login, String password);

    CredentialResult completeMfa(String reference, String bindingHash, String code);

    BindReceipt bind(Bind command);

    enum LoginStatus { CHALLENGE_REQUIRED, REQUIRED_ACTION, AUTHENTICATED, FAILED }

    record CredentialResult(LoginStatus status, Instant expiresAt, VerifiedIdentity identity,
                            VerifiedProfile profile, UUID pendingReference, boolean verifiedMockMfa) {
        @Override public String toString() { return "CredentialResult[" + status + "]"; }
    }

    record Bind(UUID pendingReference, String attemptHash, String bindingHash, String issuer,
                String subject, UUID userId, long generation) {
        @Override public String toString() { return "Bind[REDACTED]"; }
    }

    record BindReceipt(UUID id, UUID userId, long generation, UUID pendingReference, Instant expiresAt) {
        @Override public String toString() { return "BindReceipt[REDACTED]"; }
    }

    ExternalLoginStart start(StartExternalLoginCommand command);

    VerifiedIdentity complete(CompleteExternalLoginCommand command);

    VerifiedProfile getProfile(GetExternalProfileQuery query);

    record StartExternalLoginCommand(String state, URI redirectUri) {
    }

    record CompleteExternalLoginCommand(String authorizationCode, String state, URI redirectUri) {
    }

    record GetExternalProfileQuery(String profileReference, String issuer, String externalSubject) {
    }

    record ExternalLoginStart(String authorizationUrl, Instant expiresAt) {
    }
}
