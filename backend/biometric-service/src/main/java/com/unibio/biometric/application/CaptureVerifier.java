package com.unibio.biometric.application;

import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.TemplateCipher;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.biometric.domain.Template;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

import static com.unibio.biometric.domain.BiometricException.Code.*;

@Component
@RequiredArgsConstructor
public class CaptureVerifier {
    private final BiometricEnginePort engine;
    private final TemplateCipher cipher;

    @org.springframework.beans.factory.annotation.Value("${BIOMETRIC_PULSE_LOCAL_TEST_ENABLED:false}")
    private boolean pulseLocalTest;
    @org.springframework.beans.factory.annotation.Value("${BIOMETRIC_SFACE_LOCAL_THRESHOLD:0.5}")
    private float localThreshold = 0.5f;

    @jakarta.annotation.PostConstruct
    void validateThreshold() {
        if (!Float.isFinite(localThreshold) || localThreshold < 0 || localThreshold > 1) throw new IllegalArgumentException("Invalid SFace threshold");
    }

    public String verify(Actor actor, Template template, String challenge, List<byte[]> frames) {
        return verify(actor, template, null, challenge, frames);
    }

    public String verify(Actor actor, Template template, Template previous, String challenge, List<byte[]> frames) {
        if (previous != null && (!previous.modelVersion().equals(template.modelVersion())
                || !previous.padModelVersion().equals(template.padModelVersion())
                || !previous.source().equals(template.source()) || previous.dimension() != template.dimension())) {
            throw new BiometricException(MODEL_MISMATCH);
        }
        var presentation = engine.evaluate(frames, challenge, template.padModelVersion());
        if (!template.source().equals(presentation.source()) || !template.padModelVersion().equals(presentation.padModelVersion())) throw new BiometricException(MODEL_MISMATCH);
        if (!"PASS".equals(presentation.decision())) return "PRESENTATION_" + presentation.decision();
        var probe = engine.extract(frames.getFirst(), template.modelVersion());
        if (!probe.qualityPassed()) return "QUALITY_REJECTED";
        requireTemplate(probe, template.modelVersion(), template.source(), template.dimension());
        try {
            boolean matches = previous == null || matches(actor, previous, probe.embedding());
            return matches && matches(actor, template, probe.embedding()) ? null : "FACE_MISMATCH";
        } finally { Arrays.fill(probe.embedding(), 0); }
    }

    private boolean matches(Actor actor, Template template, float[] probe) {
        float[] reference = cipher.decrypt(actor.subjectId(), template);
        try {
            var comparison = engine.compare(reference, probe, template.modelVersion(), template.source());
            if (!template.source().equals(comparison.source()) || !template.modelVersion().equals(comparison.modelVersion())
                    || !Float.isFinite(comparison.similarity()) || comparison.similarity() < -1f || comparison.similarity() > 1f) throw new BiometricException(MODEL_MISMATCH);
            if ("MOCK".equals(template.source())) return comparison.similarity() >= 0.99999f;
            if (pulseLocalTest && "PULSE".equals(actor.source()) && "LOCAL_TEST".equals(template.source())) {
                // Предварительный порог локального MVP. Источник не допускается к внешнему dispatch.
                return comparison.similarity() >= localThreshold;
            }
            throw new BiometricException(SOURCE_MISMATCH);
        } finally { Arrays.fill(reference, 0); }
    }

    public static void requireFrames(List<byte[]> frames) {
        if (frames == null || frames.isEmpty() || frames.size() > 5
                || frames.stream().anyMatch(frame -> frame == null || frame.length == 0 || frame.length > 1024 * 1024)
                || frames.stream().mapToLong(frame -> frame.length).sum() > 5L * 1024 * 1024) throw new BiometricException(INVALID_CAPTURE);
    }

    public static void requireTemplate(BiometricEnginePort.Extracted template, String version, String source, int dimension) {
        if (!template.qualityPassed()) throw new BiometricException(QUALITY_REJECTED);
        if (!version.equals(template.modelVersion()) || !source.equals(template.source())
                || template.embedding().length != dimension || dimension < 1 || dimension > 4096) throw new BiometricException(MODEL_MISMATCH);
        double norm = 0;
        for (float value : template.embedding()) {
            if (!Float.isFinite(value)) throw new BiometricException(MODEL_MISMATCH);
            norm += (double) value * value;
        }
        if (norm == 0) throw new BiometricException(MODEL_MISMATCH);
    }
}
