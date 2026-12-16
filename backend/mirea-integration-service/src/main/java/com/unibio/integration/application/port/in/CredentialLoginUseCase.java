package com.unibio.integration.application.port.in;

import com.unibio.integration.domain.model.UniversityProfile;
import java.time.Instant;

public interface CredentialLoginUseCase {
    LoginResult login(String reference, String browserBindingHash, String login, String password);
    LoginResult completeMfa(String reference, String browserBindingHash, String code);

    record LoginResult(boolean authenticated, Instant expiresAt, String issuer,
                       String externalSubject, UniversityProfile profile) {
    }
}
