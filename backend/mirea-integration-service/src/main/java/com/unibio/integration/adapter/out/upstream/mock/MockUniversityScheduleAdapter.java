package com.unibio.integration.adapter.out.upstream.mock;

import com.unibio.integration.application.port.out.UniversitySchedulePort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Component
@ConditionalOnProperty(prefix = "unibio.integration.identity", name = "mode", havingValue = "mock", matchIfMissing = true)
public class MockUniversityScheduleAdapter implements UniversitySchedulePort {
    @Override public List<Lesson> get(UUID userId, LocalDate from, LocalDate to) {
        return from.datesUntil(to.plusDays(1)).filter(date -> date.getDayOfWeek().getValue() <= 5).map(date -> {
            var id = UUID.nameUUIDFromBytes(("mock-schedule:" + userId + ":" + date).getBytes(StandardCharsets.UTF_8));
            var start = date.atTime(9, 0).atOffset(ZoneOffset.ofHours(3));
            return new Lesson(id, start, start.plusMinutes(90), "Тестовое занятие");
        }).toList();
    }
}
