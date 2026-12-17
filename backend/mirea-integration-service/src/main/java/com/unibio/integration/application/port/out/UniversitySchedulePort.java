package com.unibio.integration.application.port.out;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface UniversitySchedulePort {
    default String source() { return "MOCK"; }
    record Lesson(UUID id, OffsetDateTime startsAt, OffsetDateTime endsAt, String title) {}
    List<Lesson> get(UUID userId, LocalDate from, LocalDate to);
}
