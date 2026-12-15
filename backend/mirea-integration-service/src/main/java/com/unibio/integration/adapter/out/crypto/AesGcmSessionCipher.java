package com.unibio.integration.adapter.out.crypto;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.integration.application.port.out.SessionCipher;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@Component
public class AesGcmSessionCipher implements SessionCipher {

    private static final int NONCE_LENGTH = 12;
    private static final int TAG_LENGTH = 128;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final SessionCryptoProperties properties;
    private final SecretKeySpec key;
    private final SecureRandom secureRandom = new SecureRandom();

    public AesGcmSessionCipher(SessionCryptoProperties properties) {
        this.properties = properties;
        byte[] keyBytes = Base64.getDecoder().decode(properties.getKey());
        if (keyBytes.length != 32) {
            throw new IllegalArgumentException("Session encryption key must contain exactly 32 bytes");
        }
        this.key = new SecretKeySpec(keyBytes, "AES");
    }

    @Override
    public byte[] encrypt(UUID userId, Map<String, String> credentials) {
        try {
            byte[] nonce = new byte[NONCE_LENGTH];
            secureRandom.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH, nonce));
            cipher.updateAAD(userId.toString().getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(OBJECT_MAPPER.writeValueAsBytes(credentials));
            return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
        } catch (GeneralSecurityException | JsonProcessingException exception) {
            throw new IllegalStateException("Unable to encrypt university session", exception);
        }
    }

    @Override
    public Map<String, String> decrypt(UUID userId, byte[] ciphertext) {
        try {
            if (ciphertext == null || ciphertext.length <= NONCE_LENGTH) {
                throw new IllegalArgumentException("Encrypted university session is invalid");
            }
            ByteBuffer buffer = ByteBuffer.wrap(ciphertext);
            byte[] nonce = new byte[NONCE_LENGTH];
            buffer.get(nonce);
            byte[] encrypted = new byte[buffer.remaining()];
            buffer.get(encrypted);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH, nonce));
            cipher.updateAAD(userId.toString().getBytes(StandardCharsets.UTF_8));
            byte[] plaintext = cipher.doFinal(encrypted);
            return Map.copyOf(OBJECT_MAPPER.readValue(plaintext, new TypeReference<Map<String, String>>() {
            }));
        } catch (GeneralSecurityException | java.io.IOException | IllegalArgumentException exception) {
            throw new IllegalStateException("Unable to decrypt university session", exception);
        }
    }

    @Override
    public String keyRef() {
        return properties.getKeyRef();
    }
}

