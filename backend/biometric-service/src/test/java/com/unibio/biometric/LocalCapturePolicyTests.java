package com.unibio.biometric;

import com.unibio.biometric.application.CaptureVerifier;
import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.TemplateCipher;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.Template;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LocalCapturePolicyTests {
    private final BiometricEnginePort engine = mock(BiometricEnginePort.class);
    private final TemplateCipher cipher = mock(TemplateCipher.class);
    private final CaptureVerifier verifier = new CaptureVerifier(engine, cipher);
    private final Template template = mock(Template.class);
    private final Actor actor = new Actor(UUID.randomUUID(), "a".repeat(64), Instant.now().plusSeconds(60),
            "urn:unibio:provider:pulse", "fixture-user", "PULSE");
    private final List<byte[]> frames = List.of(new byte[]{1}, new byte[]{2}, new byte[]{3});

    @BeforeEach void setup() {
        when(template.source()).thenReturn("LOCAL_TEST");
        when(template.modelVersion()).thenReturn("fixture-sface");
        when(template.padModelVersion()).thenReturn("fixture-pad");
        when(template.dimension()).thenReturn(128);
        when(engine.evaluate(any(), any(), any())).thenReturn(new BiometricEnginePort.Presentation("PASS", "fixture-pad", "LOCAL_TEST"));
        when(engine.extract(any(), any())).thenAnswer(call -> {
            var probe = new float[128]; probe[0] = 1;
            return new BiometricEnginePort.Extracted(probe, true, "fixture-sface", "LOCAL_TEST");
        });
        when(cipher.decrypt(any(), any())).thenAnswer(call -> new float[128]);
        when(engine.compare(any(), any(), any(), any())).thenReturn(new BiometricEnginePort.Comparison(0.7f, "fixture-sface", "LOCAL_TEST"));
    }

    @Test void localInferenceRequiresExplicitOptIn() {
        assertThatThrownBy(() -> verifier.verify(actor, template, "fixture-challenge", frames)).hasMessage("SOURCE_MISMATCH");
        ReflectionTestUtils.setField(verifier, "pulseLocalTest", true);
        assertThat(verifier.verify(actor, template, "fixture-challenge", frames)).isNull();
    }

    @Test void failedPadCannotBeOverriddenByFaceSimilarity() {
        ReflectionTestUtils.setField(verifier, "pulseLocalTest", true);
        when(engine.evaluate(any(), any(), any())).thenReturn(new BiometricEnginePort.Presentation("FAIL", "fixture-pad", "LOCAL_TEST"));
        assertThat(verifier.verify(actor, template, "fixture-challenge", frames)).isEqualTo("PRESENTATION_FAIL");
        verify(engine, never()).extract(any(), any());
        verifyNoInteractions(cipher);
    }
}
