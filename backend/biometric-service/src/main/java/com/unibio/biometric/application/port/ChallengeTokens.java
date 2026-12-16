package com.unibio.biometric.application.port;

import java.util.UUID;

public interface ChallengeTokens {
    String issue(UUID enrollmentId, String sessionBinding);
    String hash(String token);
}
