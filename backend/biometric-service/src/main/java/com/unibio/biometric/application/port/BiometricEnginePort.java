package com.unibio.biometric.application.port;

import java.util.List;

public interface BiometricEnginePort {
    ModelInfo modelInfo();
    Extracted extract(byte[] image, String modelVersion);
    Presentation evaluate(List<byte[]> frames, String context, String padModelVersion);
    Comparison compare(float[] reference, float[] probe, String modelVersion, String source);

    record ModelInfo(String modelVersion, String padModelVersion, int dimension, String source) {}
    record Extracted(float[] embedding, boolean qualityPassed, String modelVersion, String source) {
        @Override public String toString() { return "Extracted[REDACTED]"; }
    }
    record Presentation(String decision, String padModelVersion, String source) {}
    record Comparison(float similarity, String modelVersion, String source) {}
}
