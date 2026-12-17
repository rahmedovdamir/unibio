package com.unibio.attendance.adapter.in.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.unibio.attendance.application.AttendanceService;
import com.unibio.attendance.domain.Actor;
import com.unibio.attendance.domain.Attempt;
import com.unibio.attendance.domain.AttendanceException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/attendance/attempts")
@RequiredArgsConstructor
public class AttendanceController {
    private final AttendanceService attendance;
    private final ObjectMapper mapper;

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record StartRequest(String qrPayload) { @Override public String toString() { return "StartRequest[REDACTED]"; } }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record ConfirmRequest(String grantRef, String qrPayload) { @Override public String toString() { return "ConfirmRequest[REDACTED]"; } }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record AttemptView(UUID attemptId, String status, UUID verificationId, String challenge, Instant expiresAt,
                       String code, String receipt, Instant confirmedAt, String source) {
        static AttemptView of(Attempt a, String challenge, String source) {
            return new AttemptView(a.id(), a.state(), a.verificationId(), challenge, a.expiresAt(), a.code(), a.receipt(), a.confirmedAt(), a.demo() ? "DEMO" : source);
        }
        @Override public String toString() { return "AttemptView[id=" + attemptId + ", status=" + status + "]"; }
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    AttemptView start(@AuthenticationPrincipal Actor actor, @RequestHeader("Idempotency-Key") String key, HttpServletRequest request) throws IOException {
        var body = body(request, StartRequest.class);
        var started = attendance.start(actor, key, body.qrPayload());
        return AttemptView.of(started.attempt(), started.challenge(), actor.source());
    }
    @GetMapping("/{id}")
    AttemptView status(@AuthenticationPrincipal Actor actor, @PathVariable UUID id, CsrfToken csrf) {
        csrf.getToken();
        return AttemptView.of(attendance.status(actor, id), null, actor.source());
    }
    @PostMapping("/{id}/confirm")
    AttemptView confirm(@AuthenticationPrincipal Actor actor, @PathVariable UUID id, HttpServletRequest request) throws IOException {
        var body = body(request, ConfirmRequest.class);
        return AttemptView.of(attendance.confirm(actor, id, body.grantRef(), body.qrPayload()), null, actor.source());
    }
    private <T> T body(HttpServletRequest request, Class<T> type) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(16 * 1024 + 1);
        if (bytes.length > 16 * 1024) throw new BodyTooLarge();
        T value = mapper.readValue(bytes, type);
        if (value == null) throw new AttendanceException(AttendanceException.Code.INVALID_REQUEST);
        return value;
    }
    static class BodyTooLarge extends RuntimeException {}
}
