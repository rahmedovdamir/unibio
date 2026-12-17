package com.unibio.attendance.adapter.out.rpc;

import com.unibio.attendance.application.port.UniversitySchedulePort;
import com.unibio.attendance.domain.AttendanceException;
import com.unibio.integration.grpc.contract.GetScheduleRequest;
import com.unibio.integration.grpc.contract.UniversityScheduleServiceGrpc;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.unibio.attendance.domain.AttendanceException.Code.DEPENDENCY_UNAVAILABLE;

@Component
@RequiredArgsConstructor
class UniversityScheduleGrpcAdapter implements UniversitySchedulePort {
    private final UniversityScheduleServiceGrpc.UniversityScheduleServiceBlockingStub stub;

    @org.springframework.beans.factory.annotation.Value("${MIREA_AUTH_MODE:pulse}")
    private String mode = "mock";

    @Override
    public List<Lesson> get(UUID userId, LocalDate from, LocalDate to) {
        try {
            var response = stub.withDeadlineAfter(25, TimeUnit.SECONDS).getSchedule(GetScheduleRequest.newBuilder()
                    .setUserId(userId.toString()).setFromDate(from.toString()).setToDate(to.toString()).build());
            if (!mode.toUpperCase(java.util.Locale.ROOT).equals(response.getSource()) || response.getLessonsCount() > 3100) {
                throw new AttendanceException(DEPENDENCY_UNAVAILABLE);
            }
            return response.getLessonsList().stream().map(lesson -> {
                var start = OffsetDateTime.parse(lesson.getStartsAt());
                var end = OffsetDateTime.parse(lesson.getEndsAt());
                if (start.toLocalDate().isBefore(from) || start.toLocalDate().isAfter(to)
                        || !end.isAfter(start) || lesson.getTitle().isBlank() || lesson.getTitle().length() > 500) {
                    throw new AttendanceException(DEPENDENCY_UNAVAILABLE);
                }
                return new Lesson(UUID.fromString(lesson.getLessonId()), start, end, lesson.getTitle());
            }).toList();
        } catch (StatusRuntimeException | DateTimeParseException | IllegalArgumentException exception) {
            throw new AttendanceException(DEPENDENCY_UNAVAILABLE);
        }
    }
}
