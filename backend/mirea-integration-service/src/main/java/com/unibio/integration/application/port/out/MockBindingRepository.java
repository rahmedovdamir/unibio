package com.unibio.integration.application.port.out;

import com.unibio.integration.application.port.in.CredentialLoginUseCase.Bind;
import com.unibio.integration.application.port.in.CredentialLoginUseCase.Receipt;

import java.time.Instant;
import java.util.UUID;

public interface MockBindingRepository {
    UUID stage(String attemptHash, String binding, String issuer, String subject, Instant deadline);
    Receipt bind(Bind command);
    boolean hasCurrentBinding(UUID userId, String issuer, String subject);
}
