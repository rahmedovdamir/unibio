package com.unibio.biometric;

import com.unibio.biometric.application.BiometricLifecycleService;
import com.unibio.biometric.application.ConsentDocument;
import com.unibio.biometric.application.VerificationService;
import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.EnrollmentPhotoPort;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {"MIREA_AUTH_MODE=pulse", "BIOMETRIC_PULSE_LOCAL_TEST_ENABLED=true"})
@ActiveProfiles("test")
class PulseVerificationTests {
    @Autowired VerificationService verifications;
    @Autowired BiometricLifecycleService lifecycle;
    @Autowired ConsentDocument document;
    @MockitoBean EnrollmentPhotoPort photos;
    @MockitoBean BiometricEnginePort engine;

    @Test void onlyMatchingFaceAndCurrentConsentPermitOnePulseDispatch() {
        var actor = new Actor(UUID.randomUUID(), "a".repeat(64), Instant.now().plusSeconds(3600),
                "urn:unibio:provider:pulse", "student", "PULSE");
        String model = "sface", pad = "minifasnet-v2-fixture", source = "LOCAL_TEST";
        when(photos.get(actor)).thenReturn(new EnrollmentPhotoPort.Photo(new byte[]{1}, "PULSE"));
        when(engine.modelInfo()).thenReturn(new BiometricEnginePort.ModelInfo(model, pad, 128, source));
        when(engine.extract(any(), any())).thenAnswer(call -> {
            float[] vector = new float[128];
            vector[0] = 1;
            return new BiometricEnginePort.Extracted(vector, true, model, source);
        });
        when(engine.evaluate(any(), any(), any())).thenReturn(new BiometricEnginePort.Presentation("PASS", pad, source));
        var match = new BiometricEnginePort.Comparison(1, model, source);
        when(engine.compare(any(), any(), any(), any())).thenReturn(match, new BiometricEnginePort.Comparison(0, model, source), match);
        var frames = List.of(new byte[]{1}, new byte[]{2}, new byte[]{3});
        var consent = lifecycle.grant(actor, true, document.version(), document.hash());
        var enrollment = lifecycle.start(actor, "initial");
        lifecycle.capture(actor, enrollment.id(), enrollment.challenge(), frames);
        UUID operation = UUID.randomUUID();
        String digest = "d".repeat(43);
        var challenge = verifications.create(actor, operation, digest, Instant.now().plusSeconds(60));
        assertThat(challenge.source()).isEqualTo("PULSE");
        var failed = verifications.capture(actor, challenge.id(), challenge.challenge(), frames);
        assertThat(failed.code()).isEqualTo("FACE_MISMATCH");
        assertThat(failed.grantRef()).isNull();
        var passed = verifications.capture(actor, challenge.id(), challenge.challenge(), frames);
        var dispatch = verifications.consume(actor, passed.id(), passed.grantRef(), operation, digest);
        assertThat(dispatch.assertion()).isNotBlank();
        var intent = new VerificationService.DispatchIntent(passed.id(), actor.subjectId(), operation, digest,
                actor.sessionBinding(), lifecycle.status(actor).activeVersionId(), consent.id(), "pulse");
        verifications.authorizeDispatch(intent);
        assertThatThrownBy(() -> verifications.authorizeDispatch(intent)).isInstanceOf(BiometricException.class)
                .hasMessage("CHALLENGE_CONSUMED");
    }
}
