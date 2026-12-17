package com.unibio.integration.application.port.out;

import com.unibio.integration.application.port.in.CredentialLoginUseCase.Status;
import java.util.Map;

public interface PulseLoginFlow {
    Result login(String login, String password);
    Result complete(Map<String, String> continuation, String code);

    record Result(Status status, Map<String, String> context, String subject) {
        @Override public String toString() { return "PulseFlow[" + status + "]"; }
    }
}
