package com.unibio.biometric;

import com.unibio.biometric.adapter.out.crypto.LocalTemplateCipher;
import com.unibio.biometric.domain.Template;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class TemplateCipherTests {
    @Test void perTemplateKeysAndAadBindCiphertextToSubjectVersionModelAndConsent() {
        var cipher = new LocalTemplateCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var subject = UUID.randomUUID(); var version = UUID.randomUUID(); var consent = UUID.randomUUID();
        float[] vector = {0.6f, 0.8f};
        var packet = cipher.encrypt(subject, version, consent, "model-v1", "MOCK", vector);
        var template = new Template(version, UUID.randomUUID(), consent, "model-v1", "pad", 2, "MOCK", packet, "ACTIVE", Instant.MAX);
        assertThat(cipher.decrypt(subject, template)).containsExactly(vector);
        var second = cipher.encrypt(subject, version, consent, "model-v1", "MOCK", vector);
        assertThat(second.wrappedDek()).isNotEqualTo(packet.wrappedDek());
        assertThat(second.ciphertext()).isNotEqualTo(packet.ciphertext());
        assertThatThrownBy(() -> cipher.decrypt(UUID.randomUUID(), template)).isInstanceOf(IllegalStateException.class);
        var substituted = new Template(version, template.profileId(), UUID.randomUUID(), "model-v1", "pad", 2,
                "MOCK", packet, "ACTIVE", Instant.MAX);
        assertThatThrownBy(() -> cipher.decrypt(subject, substituted)).isInstanceOf(IllegalStateException.class);
        packet.ciphertext()[0] ^= 1;
        assertThatThrownBy(() -> cipher.decrypt(subject, template)).isInstanceOf(IllegalStateException.class);
    }
}
