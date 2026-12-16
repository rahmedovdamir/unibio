package com.unibio.integration.application.service;

import java.time.Duration;

public record MockLoginPolicy(boolean mfaRequired, Duration attemptTtl, String issuer,
                              String externalSubject, String displayName) {
}
