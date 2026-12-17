package com.unibio.biometric.adapter.in.web;

import com.unibio.biometric.application.OperationalRedrive;
import com.unibio.biometric.domain.Actor;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/operations")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "biometric.operator-redrive-enabled", havingValue = "true")
class OperationalRedriveController {
    private final OperationalRedrive redrive;

    @PostMapping("/outbox/{eventId}/redrive")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void event(@AuthenticationPrincipal Actor actor, @PathVariable UUID eventId) {
        redrive.event(actor, eventId);
    }

    @PostMapping("/batches/{batchId}/jobs/{jobId}/redrive")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void job(@AuthenticationPrincipal Actor actor, @PathVariable UUID batchId, @PathVariable UUID jobId) {
        redrive.job(actor, batchId, jobId);
    }
}
