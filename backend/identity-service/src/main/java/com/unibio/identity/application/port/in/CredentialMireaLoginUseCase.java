package com.unibio.identity.application.port.in;

import java.time.Instant;

public interface CredentialMireaLoginUseCase {
    LoginResponse login(String login, String password, boolean consentAccepted, String consentVersion, String consentHash);
    LoginResponse completeMfa(String challengeReference, String browserBinding, String code);

    LoginResponse resume(String challengeReference, String browserBinding);

    record LoginResponse(String status, String challengeReference, String browserBinding,
                         String sessionToken, Instant expiresAt) {
        @Override
        public String toString() {
            return "LoginResponse[status=" + status + ", credentials=REDACTED]";
        }
    }
}
