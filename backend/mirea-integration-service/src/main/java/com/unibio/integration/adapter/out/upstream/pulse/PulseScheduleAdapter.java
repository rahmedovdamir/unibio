package com.unibio.integration.adapter.out.upstream.pulse;

import com.unibio.integration.application.port.out.ExternalSessionRepository;
import com.unibio.integration.application.port.out.UniversitySchedulePort;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration.identity", name = "mode", havingValue = "pulse")
public class PulseScheduleAdapter implements UniversitySchedulePort {
    private final ExternalSessionRepository sessions;
    private final PulseHttpLoginFlow pulse;
    private final Clock clock;
    @Override public String source() { return "PULSE"; }
    @Override public List<Lesson> get(UUID userId, LocalDate from, LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= 31) throw new UniversityIdentityException();
        var session = sessions.findByUserId(userId).orElseThrow(UniversityIdentityException::new);
        if (!clock.instant().isBefore(session.expiresAt()) || !session.credentials().containsKey("__pulse_user_id")) {
            throw new UniversityIdentityException();
        }
        return pulse.lessons(session, from, to);
    }
}
