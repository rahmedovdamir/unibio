package com.unibio.identity.bootstrap;

import com.unibio.identity.adapter.out.persistence.IdentityDataCleanup;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "unibio.identity.cleanup-enabled", havingValue = "true", matchIfMissing = true)
class IdentityCleanupTask {
    private final IdentityDataCleanup cleanup;
    private final Clock clock;

    @Scheduled(initialDelayString = "${unibio.identity.cleanup-delay:30000}",
            fixedDelayString = "${unibio.identity.cleanup-delay:30000}")
    void run() { cleanup.run(clock.instant()); }
}
