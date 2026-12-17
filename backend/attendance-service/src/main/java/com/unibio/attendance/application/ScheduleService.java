package com.unibio.attendance.application;

import com.unibio.attendance.application.port.UniversitySchedulePort;
import com.unibio.attendance.domain.Actor;
import com.unibio.attendance.domain.AttendanceException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static com.unibio.attendance.domain.AttendanceException.Code.INVALID_REQUEST;

@Service
@RequiredArgsConstructor
public class ScheduleService {
    private final AttemptTransactions authorization;
    private final UniversitySchedulePort university;

    public record View(LocalDate from, LocalDate to, String source, List<UniversitySchedulePort.Lesson> lessons) {}

    public View schedule(Actor actor, String start, String end) {
        authorization.requireScheduleActor(actor);
        LocalDate from = date(start), to = date(end);
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= 31) throw new AttendanceException(INVALID_REQUEST);
        // Пользователь выбирает только даты. Владельца определяет Identity.
        var lessons = university.get(actor.subjectId(), from, to);
        authorization.requireScheduleActor(actor);
        return new View(from, to, actor.source(), lessons);
    }

    private static LocalDate date(String text) {
        if (text == null || !text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new AttendanceException(INVALID_REQUEST);
        try { return LocalDate.parse(text); }
        catch (DateTimeParseException exception) { throw new AttendanceException(INVALID_REQUEST); }
    }
}
