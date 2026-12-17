package com.unibio.biometric.adapter.in.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.biometric.domain.BiometricException;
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
    public HttpStatus status(BiometricException.Code code) {
        return switch (code) {
            case AUTH_REQUIRED -> HttpStatus.UNAUTHORIZED;
            case IDENTITY_SOURCE_UNSUPPORTED, NO_CONSENT, STEP_UP_REQUIRED, BATCH_FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case ALREADY_ACTIVE, ENROLLMENT_IN_PROGRESS, IDEMPOTENCY_CONFLICT, CHALLENGE_CONSUMED, MODEL_MISMATCH,
                    PROFILE_REQUIRED, PROFILE_VERSION_CONFLICT -> HttpStatus.CONFLICT;
            case CHALLENGE_EXPIRED -> HttpStatus.GONE;
            case QUALITY_REJECTED, PHOTO_UNAVAILABLE, SOURCE_MISMATCH -> HttpStatus.UNPROCESSABLE_ENTITY;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case DEPENDENCY_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.BAD_REQUEST;
        };
    }
    public ProblemDetail detail(HttpStatus status, String code) {
        var detail = ProblemDetail.forStatusAndDetail(status, "Biometric request could not be completed");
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
