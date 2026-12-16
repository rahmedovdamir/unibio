package com.unibio.attendance.bootstrap;

import com.unibio.attendance.application.AttemptTransactions;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.Clock;

@Configuration
class AttendanceConfiguration {
    @Bean Clock clock(@Value("${attendance.mode:mock}") String mode) {
        if (!"mock".equals(mode)) throw new IllegalStateException("Only synthetic attendance is implemented");
        return Clock.systemUTC();
    }
}

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "attendance.cleanup-enabled", havingValue = "true", matchIfMissing = true)
class AttemptRecovery {
    private final AttemptTransactions transactions;
    @Scheduled(fixedDelayString = "${attendance.cleanup-delay:5000}")
    void recover() { transactions.recover(); }
}
