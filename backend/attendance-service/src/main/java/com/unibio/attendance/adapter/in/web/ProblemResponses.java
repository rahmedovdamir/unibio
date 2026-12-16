package com.unibio.attendance.adapter.in.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.attendance.domain.AttendanceException;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import java.io.IOException;

@Component
@RequiredArgsConstructor
public class ProblemResponses {
    private final ObjectMapper mapper;
    public HttpStatus status(AttendanceException.Code code) {
        return switch (code) {
            case AUTH_REQUIRED -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN, CONSENT_REQUIRED -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case IDEMPOTENCY_CONFLICT, UNRESOLVED_OPERATION, GRANT_REJECTED -> HttpStatus.CONFLICT;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case DEPENDENCY_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.BAD_REQUEST;
        };
    }

    public ProblemDetail detail(HttpStatus status, String code) {
        var detail = ProblemDetail.forStatusAndDetail(status, "Attendance request could not be completed");
        detail.setProperty("code", code);
        return detail;
    }
    public void write(HttpServletResponse response, HttpStatus status, String code) throws IOException {
        response.setStatus(status.value());
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/problem+json");
        mapper.writeValue(response.getOutputStream(), detail(status, code));
    }
}
