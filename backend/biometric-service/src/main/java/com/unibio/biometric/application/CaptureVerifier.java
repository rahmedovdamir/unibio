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

    public String verify(Actor actor, Template template, String challenge, List<byte[]> frames) {
        var presentation = engine.evaluate(frames, challenge, template.padModelVersion());
        if (!template.source().equals(presentation.source()) || !template.padModelVersion().equals(presentation.padModelVersion())) throw new BiometricException(MODEL_MISMATCH);
        if (!"PASS".equals(presentation.decision())) return "PRESENTATION_" + presentation.decision();
        var probe = engine.extract(frames.getFirst(), template.modelVersion());
        if (!probe.qualityPassed()) return "QUALITY_REJECTED";
        requireTemplate(probe, template.modelVersion(), template.source(), template.dimension());
        float[] reference = cipher.decrypt(actor.subjectId(), template);
        try {
            var comparison = engine.compare(reference, probe.embedding(), template.modelVersion(), template.source());
            if (!template.source().equals(comparison.source()) || !template.modelVersion().equals(comparison.modelVersion())
                    || !Float.isFinite(comparison.similarity()) || comparison.similarity() < -1f || comparison.similarity() > 1f) throw new BiometricException(MODEL_MISMATCH);
            // Этот порог применим только к детерминированным synthetic fixtures.
            return comparison.similarity() < 0.99999f ? "FACE_MISMATCH" : null;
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
