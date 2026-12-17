package com.unibio.attendance.application.port;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface UniversitySchedulePort {
    record Lesson(UUID id, OffsetDateTime startsAt, OffsetDateTime endsAt, String title) {}
    List<Lesson> get(UUID userId, LocalDate from, LocalDate to);
}
