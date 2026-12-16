package com.unibio.biometric.application.port;

import com.unibio.biometric.domain.Template;
import com.unibio.biometric.domain.Template.ProtectedTemplate;
import java.util.UUID;

public interface TemplateCipher {
    ProtectedTemplate encrypt(UUID subjectId, UUID versionId, UUID consentId, String modelVersion, String source, float[] vector);
    float[] decrypt(UUID subjectId, Template template);
}
