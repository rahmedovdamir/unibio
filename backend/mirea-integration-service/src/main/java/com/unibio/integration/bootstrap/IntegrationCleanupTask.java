package com.unibio.integration.bootstrap;

import com.unibio.integration.adapter.out.persistence.IntegrationDataCleanup;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "unibio.integration.cleanup-enabled", havingValue = "true", matchIfMissing = true)
class IntegrationCleanupTask {
    private final IntegrationDataCleanup cleanup;
    private final Clock clock;

    @Scheduled(initialDelayString = "${unibio.integration.cleanup-delay:30000}",
            fixedDelayString = "${unibio.integration.cleanup-delay:30000}")
    void run() { cleanup.run(clock.instant()); }
}
