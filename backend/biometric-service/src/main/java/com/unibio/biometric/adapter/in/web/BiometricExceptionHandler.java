package com.unibio.biometric.adapter.in.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.unibio.biometric.domain.BiometricException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
@RequiredArgsConstructor
@Slf4j
class BiometricExceptionHandler {
    private final ProblemResponses problems;
    @ExceptionHandler(BiometricException.class)
    ResponseEntity<ProblemDetail> biometric(BiometricException exception) {
        return response(problems.status(exception.code()), exception.code().name());
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, JsonProcessingException.class,
            MissingRequestHeaderException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalid() { return response(HttpStatus.BAD_REQUEST, "INVALID_REQUEST"); }
    @ExceptionHandler(BiometricController.BodyTooLarge.class)
    ResponseEntity<ProblemDetail> large() { return response(HttpStatus.PAYLOAD_TOO_LARGE, "REQUEST_TOO_LARGE"); }
    @ExceptionHandler({org.springframework.web.servlet.resource.NoResourceFoundException.class,
            org.springframework.web.servlet.NoHandlerFoundException.class})
    ResponseEntity<ProblemDetail> missing() { return response(HttpStatus.NOT_FOUND, "NOT_FOUND"); }
    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception exception) {
        log.error("Biometric request failed: type={}", exception.getClass().getSimpleName());
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
    }
    private ResponseEntity<ProblemDetail> response(HttpStatus status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problems.detail(status, code));
    }
}
