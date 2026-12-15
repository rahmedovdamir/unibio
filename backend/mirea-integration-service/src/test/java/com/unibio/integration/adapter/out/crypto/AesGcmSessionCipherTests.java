package com.unibio.integration.adapter.out.crypto;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AesGcmSessionCipherTests {

    private AesGcmSessionCipher cipher;

    @BeforeEach
    void setUp() {
        SessionCryptoProperties properties = new SessionCryptoProperties();
        properties.setKey("MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        properties.setKeyRef("test-v1");
        cipher = new AesGcmSessionCipher(properties);
    }

    @Test
    void encryptsAndDecryptsCredentials() {
        UUID userId = UUID.randomUUID();
        Map<String, String> credentials = Map.of("Pulse.Auth.Cookie", "test-secret");

        byte[] encrypted = cipher.encrypt(userId, credentials);
        Map<String, String> decrypted = cipher.decrypt(userId, encrypted);

        assertThat(decrypted).isEqualTo(credentials);
        assertThat(encrypted).isNotEqualTo("Pulse.Auth.Cookie".getBytes());
        assertThat(cipher.keyRef()).isEqualTo("test-v1");
    }

    @Test
    void bindsCiphertextToUser() {
        byte[] encrypted = cipher.encrypt(UUID.randomUUID(), Map.of("key", "value"));

        assertThatThrownBy(() -> cipher.decrypt(UUID.randomUUID(), encrypted))
                .isInstanceOf(IllegalStateException.class);
    }
}

