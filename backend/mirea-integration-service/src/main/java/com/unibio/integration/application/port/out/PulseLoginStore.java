package com.unibio.integration.application.port.out;

import com.unibio.integration.application.port.in.CredentialLoginUseCase.Bind;
import com.unibio.integration.application.port.in.CredentialLoginUseCase.Receipt;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public interface PulseLoginStore {
    Claim begin(String attempt, String binding, String account);
    Claim claim(String attempt, String binding);
    Completion finish(Claim claim, PulseLoginFlow.Result result);
    record Completion(com.unibio.integration.application.port.in.CredentialLoginUseCase.Status status, UUID reference) {}
    Receipt bind(Bind command);

    record Claim(String attempt, String binding, UUID contextId, UUID lease, Instant expiresAt,
                 int failures, Map<String, String> context) {
        @Override public String toString() { return "PulseClaim[REDACTED]"; }
    }
}
