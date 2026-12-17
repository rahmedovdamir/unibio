package com.unibio.biometric.bootstrap;

import com.unibio.biometric.application.BiometricLifecycleService;
import com.unibio.biometric.application.VerificationService;
import com.unibio.biometric.application.port.EnrollmentJobStore;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "biometric.cleanup-enabled", havingValue = "true", matchIfMissing = true)
class EnrollmentCleanup {
    private final BiometricLifecycleService lifecycle;
    private final VerificationService verifications;
    private final EnrollmentJobStore jobs;
    private final Clock clock;
    @Scheduled(fixedDelayString = "${biometric.cleanup-delay:30000}")
    void expire() { lifecycle.purgeExpired(); verifications.purgeExpired(); jobs.purge(clock.instant()); }
}
