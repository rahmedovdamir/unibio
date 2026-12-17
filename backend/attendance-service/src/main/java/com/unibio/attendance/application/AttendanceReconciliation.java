package com.unibio.attendance.application;

import com.unibio.attendance.application.port.AttemptRepository;
import com.unibio.attendance.application.port.UniversityAttendancePort;
import lombok.RequiredArgsConstructor;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;

@Service
@RequiredArgsConstructor
@Slf4j
public class AttendanceReconciliation {
    private final AttemptRepository attempts;
    private final UniversityAttendancePort university;
    private final Clock clock;
    private final MeterRegistry metrics;

    public int reconcile() {
        int resolved = 0;
        for (var candidate : attempts.dueReconciliations(Instant.now(clock))) {
            Instant now = Instant.now(clock);
            // После шести быстрых проверок не блокируем сверку навсегда из-за временной недоступности.
            long delay = candidate.attempts() < 5 ? (5L << candidate.attempts()) : 6 * 3600L;
            if (!attempts.claimReconciliation(candidate, now, now.plusSeconds(delay))) continue;
            try {
                var result = university.lookup(candidate).orElse(null);
                if (result != null && isTerminal(result)
                        && attempts.completeReconciliation(candidate, result, Instant.now(clock))) {
                    resolved++;
                    metrics.counter("unibio.attendance.reconciliation", "outcome", "resolved").increment();
                } else {
                    metrics.counter("unibio.attendance.reconciliation", "outcome", "unresolved").increment();
                }
            } catch (RuntimeException exception) {
                metrics.counter("unibio.attendance.reconciliation", "outcome", "error").increment();
                log.warn("Сверка посещаемости отложена: type={}", exception.getClass().getSimpleName());
            }
        }
        return resolved;
    }

    private static boolean isTerminal(UniversityAttendancePort.Result result) {
        return "CONFIRMED".equals(result.state()) || "REJECTED".equals(result.state());
    }
}
