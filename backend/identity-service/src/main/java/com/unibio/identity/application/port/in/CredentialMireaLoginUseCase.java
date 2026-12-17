package com.unibio.identity.application.port.in;

import com.unibio.identity.application.model.AuthenticatedUser;
import java.time.Instant;

public interface CredentialMireaLoginUseCase {
    LoginResponse login(String login, String password, boolean consentAccepted, String consentVersion, String consentHash);
    LoginResponse completeMfa(String challengeReference, String browserBinding, String code);

    LoginResponse startStepUp(AuthenticatedUser actor, String login, String password);
    LoginResponse verifyStepUp(AuthenticatedUser actor, String reference, String code);

    LoginResponse resume(String challengeReference, String browserBinding);

    record LoginResponse(String status, String challengeReference, String browserBinding,
                         String sessionToken, Instant expiresAt) {
        @Override
        public String toString() {
            return "LoginResponse[status=" + status + ", credentials=REDACTED]";
        }
    }
}
