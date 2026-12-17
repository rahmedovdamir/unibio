package com.unibio.integration.adapter.in.grpc;

import com.unibio.integration.application.port.out.UniversitySchedulePort;
import com.unibio.integration.grpc.contract.GetScheduleRequest;
import com.unibio.integration.grpc.contract.GetScheduleResponse;
import com.unibio.integration.grpc.contract.ScheduleLesson;
import com.unibio.integration.grpc.contract.UniversityScheduleServiceGrpc;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import net.devh.boot.grpc.server.service.GrpcService;
import org.springframework.beans.factory.ObjectProvider;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@GrpcService
@RequiredArgsConstructor
public class UniversityScheduleGrpcController extends UniversityScheduleServiceGrpc.UniversityScheduleServiceImplBase {
    private final ObjectProvider<UniversitySchedulePort> schedule;

    @Override
    public void getSchedule(GetScheduleRequest request, StreamObserver<GetScheduleResponse> observer) {
        try {
            var userId = UUID.fromString(request.getUserId());
            if (!userId.toString().equals(request.getUserId())) throw new IllegalArgumentException();
            var from = date(request.getFromDate());
            var to = date(request.getToDate());
            if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= 31) throw new IllegalArgumentException();
            var adapter = schedule.getIfAvailable();
            if (adapter == null) {
                observer.onError(Status.UNAVAILABLE.withDescription("SCHEDULE_NOT_AVAILABLE").asRuntimeException());
                return;
            }
            var response = GetScheduleResponse.newBuilder().setSource(adapter.source());
            for (var lesson : adapter.get(userId, from, to)) {
                response.addLessons(ScheduleLesson.newBuilder().setLessonId(lesson.id().toString())
                        .setStartsAt(lesson.startsAt().toString()).setEndsAt(lesson.endsAt().toString()).setTitle(lesson.title()));
            }
            observer.onNext(response.build());
            observer.onCompleted();
        } catch (IllegalArgumentException | DateTimeParseException exception) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("INVALID_SCHEDULE_RANGE").asRuntimeException());
        } catch (RuntimeException exception) {
            observer.onError(Status.UNAVAILABLE.withDescription("SCHEDULE_NOT_AVAILABLE").asRuntimeException());
        }
    }

    private static LocalDate date(String text) {
        if (!text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException();
        return LocalDate.parse(text);
    }
}
