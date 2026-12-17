package com.unibio.integration.adapter.in.web;

import com.unibio.integration.application.port.in.GetMockAuthorizationResponseUseCase;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import com.unibio.integration.domain.model.UniversityAuthorizationResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration", name = "mode", havingValue = "mock", matchIfMissing = true)
public class MockUniversityIdentityController {

    private final GetMockAuthorizationResponseUseCase authorizationResponses;

    @GetMapping("/mock/sso/authorize")
    ResponseEntity<?> authorize(@RequestParam("request") String requestId) {
        try {
            UniversityAuthorizationResponse response = authorizationResponses.get(requestId);
            URI callback = UriComponentsBuilder.fromUri(response.redirectUri())
                    .queryParam("code", response.authorizationCode())
                    .queryParam("state", response.state())
                    .build()
                    .toUri();
            return ResponseEntity.status(HttpStatus.FOUND)
                    .cacheControl(CacheControl.noStore())
                    .location(callback)
                    .build();
        } catch (UniversityIdentityException exception) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.BAD_REQUEST, "Mock authorization request is unknown or expired");
            problem.setTitle("Mock login failed");
            problem.setProperty("code", "MOCK_LOGIN_REQUEST_INVALID");
            return ResponseEntity.badRequest()
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .cacheControl(CacheControl.noStore())
                    .body(problem);
        }
    }
}
