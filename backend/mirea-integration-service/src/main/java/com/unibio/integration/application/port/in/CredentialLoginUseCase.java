package com.unibio.integration.application.port.in;

import com.unibio.integration.domain.model.UniversityProfile;
import java.time.Instant;
import java.util.UUID;

public interface CredentialLoginUseCase {
    LoginResult login(String reference, String browserBindingHash, String login, String password);
    LoginResult completeMfa(String reference, String browserBindingHash, String code);

    Receipt bind(Bind command);

    enum Status { CHALLENGE_REQUIRED, REQUIRED_ACTION, AUTHENTICATED, FAILED }

    record LoginResult(Status status, Instant expiresAt, String issuer, String externalSubject,
                       UniversityProfile profile, UUID pendingReference, boolean verifiedMockMfa) {
        public boolean authenticated() { return status == Status.AUTHENTICATED; }
        @Override public String toString() { return "LoginResult[" + status + "]"; }
    }

    record Bind(UUID pendingReference, String attemptHash, String browserBindingHash,
                String issuer, String subject, UUID userId, long generation) {
        @Override public String toString() { return "Bind[REDACTED]"; }
    }

    record Receipt(UUID id, UUID userId, long generation, UUID pendingReference, Instant expiresAt) {
        @Override public String toString() { return "Receipt[REDACTED]"; }
    }
}
