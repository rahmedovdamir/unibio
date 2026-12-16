package com.unibio.identity.application.port.out;

import com.unibio.identity.application.model.VerifiedIdentity;
import com.unibio.identity.application.model.VerifiedProfile;

import java.net.URI;
import java.time.Instant;

public interface UniversityIdentityPort {

    CredentialResult login(String reference, String bindingHash, String login, String password);

    CredentialResult completeMfa(String reference, String bindingHash, String code);

    record CredentialResult(boolean authenticated, Instant expiresAt,
                            VerifiedIdentity identity, VerifiedProfile profile) {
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
