package com.unibio.identity.adapter.in.web;

import org.springframework.http.converter.HttpMessageNotReadableException;
import com.unibio.identity.application.exception.ExternalAuthenticationException;
import com.unibio.identity.application.exception.IntegrationUnavailableException;
import com.unibio.identity.domain.exception.LoginAttemptValidationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@RestControllerAdvice
public class IdentityExceptionHandler {

    @ExceptionHandler(LoginAttemptValidationException.class)
    ResponseEntity<ProblemDetail> handleInvalidAttempt(LoginAttemptValidationException exception) {
        return switch (exception.reason()) {
            case UNKNOWN_STATE -> problem(
                    HttpStatus.BAD_REQUEST, "Login state is unknown", "UNKNOWN_STATE");
            case EXPIRED_STATE -> problem(
                    HttpStatus.GONE, "Login attempt has expired", "LOGIN_ATTEMPT_EXPIRED");
            case REPLAYED_STATE -> problem(
                    HttpStatus.CONFLICT, "Login attempt was already consumed", "LOGIN_ATTEMPT_REPLAYED");
            case BROWSER_BINDING_MISMATCH -> problem(
                    HttpStatus.BAD_REQUEST,
                    "Login attempt is not bound to this browser",
                    "LOGIN_ATTEMPT_BINDING_INVALID");
        };
    }

    @ExceptionHandler(ExternalAuthenticationException.class)
    ResponseEntity<ProblemDetail> handleExternalAuthentication() {
        return problem(
                HttpStatus.UNAUTHORIZED,
                "External authorization response could not be verified",
                "EXTERNAL_AUTH_FAILED");
    }

    @ExceptionHandler(IntegrationUnavailableException.class)
    ResponseEntity<ProblemDetail> handleUnavailableIntegration() {
        return problem(
                HttpStatus.SERVICE_UNAVAILABLE,
                "University integration is temporarily unavailable",
                "INTEGRATION_UNAVAILABLE");
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ProblemDetail> handleMissingParameter() {
        return problem(HttpStatus.BAD_REQUEST, "Required callback parameters are missing", "INVALID_CALLBACK");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> handleMalformedBody() {
        return problem(HttpStatus.BAD_REQUEST, "Request body is invalid", "INVALID_REQUEST");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> handleInvalidRequest() {
        return problem(HttpStatus.BAD_REQUEST, "Request is invalid", "INVALID_REQUEST");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception exception) {
        log.error("Unhandled Identity request error: type={}", exception.getClass().getSimpleName());
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Internal request error", "INTERNAL_ERROR");
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail, String code) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setProperty("code", code);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore())
                .body(problem);
    }
}
