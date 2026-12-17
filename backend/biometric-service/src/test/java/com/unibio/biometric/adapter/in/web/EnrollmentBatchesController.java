package com.unibio.biometric.adapter.in.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.biometric.application.EnrollmentBatches;
import com.unibio.biometric.application.port.EnrollmentJobStore;
import com.unibio.biometric.domain.Actor;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/enrollment-batches")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "biometric.batch-enabled", havingValue = "true")
class EnrollmentBatchesController {
    private final EnrollmentBatches batches;
    private final ObjectMapper json;

    record Request(List<UUID> subjects) {}

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    EnrollmentJobStore.Summary enqueue(@AuthenticationPrincipal Actor actor, @RequestHeader("Idempotency-Key") String key,
                                       HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(65_537);
        if (body.length > 65_536) throw new BiometricController.BodyTooLarge();
        Request parsed = json.readValue(body, Request.class);
        return batches.enqueue(actor, key, parsed == null ? null : parsed.subjects());
    }

    @GetMapping("/{id}")
    EnrollmentJobStore.Summary status(@AuthenticationPrincipal Actor actor, @PathVariable UUID id) {
        return batches.status(actor, id);
    }
}
