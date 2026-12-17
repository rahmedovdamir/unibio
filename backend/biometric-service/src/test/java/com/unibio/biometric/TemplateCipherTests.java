package com.unibio.biometric;

import com.unibio.biometric.adapter.out.crypto.LocalTemplateCipher;
import com.unibio.biometric.domain.Template;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class TemplateCipherTests {
    @Test void testRotationWritesNewVersionAndOnlyReadsExplicitlyRetainedVersions() {
        String oldKey = Base64.getEncoder().encodeToString(new byte[32]);
        byte[] nextBytes = new byte[32];
        nextBytes[0] = 1;
        String nextKey = Base64.getEncoder().encodeToString(nextBytes);
        var before = new LocalTemplateCipher(oldKey);
        var subject = UUID.randomUUID(); var id = UUID.randomUUID(); var consent = UUID.randomUUID(); var profile = UUID.randomUUID();
        float[] probe = {1, 0};
        var old = before.encrypt(subject, id, consent, "model", "MOCK", probe);
        var template = new Template(id, profile, consent, "model", "pad", 2, "MOCK", old, "ACTIVE", Instant.MAX);
        var during = new LocalTemplateCipher("local", "local-test-v2", nextKey, "local-test-v1:" + oldKey);
        assertThat(during.decrypt(subject, template)).containsExactly(probe);
        var fresh = during.encrypt(subject, id, consent, "model", "MOCK", probe);
        assertThat(fresh.keyVersion()).isEqualTo("local-test-v2");
        assertThatThrownBy(() -> before.decrypt(subject,
                new Template(id, profile, consent, "model", "pad", 2, "MOCK", fresh, "ACTIVE", Instant.MAX)))
                .hasMessage("Unknown template key version");
        var retired = new LocalTemplateCipher("local", "local-test-v2", nextKey, "");
        assertThatThrownBy(() -> retired.decrypt(subject, template)).hasMessage("Unknown template key version");
        assertThatThrownBy(() -> new LocalTemplateCipher("local", "local-test-v2", oldKey, "local-test-v1:" + oldKey))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LocalTemplateCipher("production", "local-test-v1", oldKey, ""))
                .isInstanceOf(IllegalStateException.class);
    }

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
