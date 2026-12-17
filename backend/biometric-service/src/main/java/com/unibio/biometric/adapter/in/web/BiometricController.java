package com.unibio.biometric.adapter.in.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.biometric.application.BiometricLifecycleService;
import com.unibio.biometric.application.ConsentDocument;
import com.unibio.biometric.application.VerificationService;
import com.unibio.biometric.application.port.EnrollmentPhotoPort;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.biometric.domain.Consent;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/biometrics")
@RequiredArgsConstructor
public class BiometricController {
    private final BiometricLifecycleService lifecycle;
    private final VerificationService verifications;
    private final ConsentDocument document;
    private final ObjectMapper mapper;
    private final EnrollmentPhotoPort photos;

    record ConsentRequest(boolean accepted, String version, String documentHash) {}
    record ConsentResponse(UUID id, String policyVersion, Instant grantedAt, Instant expiresAt, String source) {
        static ConsentResponse of(Consent value, String source) {
            return new ConsentResponse(value.id(), value.policyVersion(), value.grantedAt(), value.expiresAt(), source);
        }
    }
    record RenewalRequest(UUID expectedActiveVersionId) {}
    record CaptureRequest(String challenge, List<byte[]> frames) {
        @Override public String toString() { return "CaptureRequest[REDACTED]"; }
    }

    @GetMapping("/consent-document")
    Map<String, String> document(CsrfToken csrf) {
        csrf.getToken();
        return Map.of("version", document.version(), "text", document.text(), "hash", document.hash(), "source", document.source());
    }
    @GetMapping("/me")
    BiometricLifecycleService.ProfileView status(@AuthenticationPrincipal Actor actor, CsrfToken csrf) {
        csrf.getToken();
        return lifecycle.status(actor);
    }
    @GetMapping("/me/photo")
    ResponseEntity<byte[]> photo(@AuthenticationPrincipal Actor actor) {
        if (!"PULSE".equals(actor.source())) return ResponseEntity.notFound().build();
        byte[] image = photos.get(actor).image();
        MediaType type;
        if (image.length >= 3 && image[0] == (byte) 0xff && image[1] == (byte) 0xd8 && image[2] == (byte) 0xff) {
            type = MediaType.IMAGE_JPEG;
        } else if (image.length >= 8 && java.nio.ByteBuffer.wrap(image).getLong() == 0x89504e470d0a1a0aL) {
            type = MediaType.IMAGE_PNG;
        } else {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().contentType(type).body(image);
    }
    @PostMapping("/consents")
    ResponseEntity<ConsentResponse> consent(@AuthenticationPrincipal Actor actor, HttpServletRequest request) throws IOException {
        ConsentRequest body = body(request, ConsentRequest.class, 64 * 1024);
        return ResponseEntity.status(HttpStatus.CREATED).body(ConsentResponse.of(
                lifecycle.grant(actor, body.accepted(), body.version(), body.documentHash()), actor.source()));
    }
    @PostMapping("/enrollments")
    ResponseEntity<BiometricLifecycleService.EnrollmentView> start(@AuthenticationPrincipal Actor actor,
            @RequestHeader("Idempotency-Key") String key) {
        return ResponseEntity.status(HttpStatus.CREATED).body(lifecycle.start(actor, key));
    }
    @PostMapping("/enrollments/{id}/capture")
    BiometricLifecycleService.EnrollmentView capture(@AuthenticationPrincipal Actor actor, @PathVariable UUID id,
                                                     HttpServletRequest request) throws IOException {
        var body = body(request, CaptureRequest.class, 7 * 1024 * 1024);
        return lifecycle.capture(actor, id, body.challenge(), body.frames());
    }
    @GetMapping("/enrollments/{id}")
    BiometricLifecycleService.EnrollmentView enrollment(@AuthenticationPrincipal Actor actor, @PathVariable UUID id) {
        return lifecycle.enrollment(actor, id);
    }
    @PostMapping("/renewals")
    ResponseEntity<BiometricLifecycleService.EnrollmentView> startRenewal(@AuthenticationPrincipal Actor actor,
            @RequestHeader("Idempotency-Key") String key, HttpServletRequest request) throws IOException {
        var input = body(request, RenewalRequest.class, 64 * 1024);
        return ResponseEntity.status(HttpStatus.CREATED).body(lifecycle.startRenewal(actor, key, input.expectedActiveVersionId()));
    }
    @GetMapping("/renewals/{id}")
    BiometricLifecycleService.EnrollmentView renewal(@AuthenticationPrincipal Actor actor, @PathVariable UUID id) {
        return lifecycle.renewal(actor, id);
    }
    @PostMapping("/renewals/{id}/capture")
    BiometricLifecycleService.EnrollmentView captureRenewal(@AuthenticationPrincipal Actor actor, @PathVariable UUID id,
                                                            HttpServletRequest request) throws IOException {
        var input = body(request, CaptureRequest.class, 7 * 1024 * 1024);
        return lifecycle.captureRenewal(actor, id, input.challenge(), input.frames());
    }
    @PostMapping("/verifications/{id}/capture")
    VerificationService.View verify(@AuthenticationPrincipal Actor actor, @PathVariable UUID id,
                                    HttpServletRequest request) throws IOException {
        var body = body(request, CaptureRequest.class, 7 * 1024 * 1024);
        return verifications.capture(actor, id, body.challenge(), body.frames());
    }
    @GetMapping("/verifications/{id}")
    VerificationService.View verification(@AuthenticationPrincipal Actor actor, @PathVariable UUID id) {
        return verifications.status(actor, id);
    }
    @PostMapping("/consents/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@AuthenticationPrincipal Actor actor, @PathVariable UUID id) { lifecycle.revoke(actor, id); }
    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void delete(@AuthenticationPrincipal Actor actor) { lifecycle.delete(actor); }

    private <T> T body(HttpServletRequest request, Class<T> type, int limit) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(limit + 1);
        if (bytes.length > limit) throw new BodyTooLarge();
        T value = mapper.readValue(bytes, type);
        if (value == null) throw new BiometricException(BiometricException.Code.INVALID_CAPTURE);
        return value;
    }

    static class BodyTooLarge extends RuntimeException {}
}
