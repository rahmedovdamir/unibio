package com.unibio.biometric.adapter.out.crypto;

import com.unibio.biometric.application.port.TemplateCipher;
import com.unibio.biometric.domain.Template;
import com.unibio.biometric.domain.Template.ProtectedTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class LocalTemplateCipher implements TemplateCipher {
    private static final String DEFAULT_VERSION = "local-test-v1";
    private static final String DEVELOPMENT_KEY = "VLcJBt2WV1ghlD2/DLEb76SJ76Uy9CLkXfTMxUWKWR0=";
    private final String activeVersion;
    private final Map<String, byte[]> keys;
    private final SecureRandom random = new SecureRandom();

    public LocalTemplateCipher(String encodedKey) {
        this("local", DEFAULT_VERSION, encodedKey, "");
    }

    @Autowired
    public LocalTemplateCipher(@Value("${biometric.mode:local}") String mode,
                               @Value("${biometric.master-key-version:local-test-v1}") String activeVersion,
                               @Value("${biometric.master-key}") String encodedKey,
                               @Value("${biometric.previous-master-keys:}") String previous) {
        if (!"local".equals(mode)) throw new IllegalStateException("Local wrapping is only available in local mode");
        this.activeVersion = requireVersion(activeVersion);
        byte[] active = decode(encodedKey);
        if (!DEFAULT_VERSION.equals(activeVersion) && Arrays.equals(active, decode(DEVELOPMENT_KEY))) {
            throw new IllegalArgumentException("Rotated wrapping version requires a new key");
        }
        var configured = new HashMap<String, byte[]>();
        configured.put(activeVersion, active);
        if (!previous.isEmpty()) {
            String[] entries = previous.split(",", -1);
            if (entries.length > 4) throw new IllegalArgumentException("Too many retained wrapping keys");
            for (String entry : entries) {
                String[] parts = entry.split(":", -1);
                if (parts.length != 2) throw new IllegalArgumentException("Invalid wrapping key entry");
                String version = requireVersion(parts[0]);
                byte[] key = decode(parts[1]);
                if (configured.containsKey(version) || configured.values().stream().anyMatch(existing -> Arrays.equals(existing, key))) {
                    throw new IllegalArgumentException("Wrapping versions must have distinct keys");
                }
                configured.put(version, key);
            }
        }
        this.keys = Map.copyOf(configured);
    }

    private static String requireVersion(String version) {
        if (!version.matches("local-test-[A-Za-z0-9._-]{1,48}")) throw new IllegalArgumentException("Invalid wrapping key version");
        return version;
    }

    private static byte[] decode(String encoded) {
        byte[] key;
        try { key = Base64.getDecoder().decode(encoded); }
        catch (IllegalArgumentException malformed) { throw new IllegalArgumentException("Invalid Base64 wrapping key"); }
        if (key.length != 32) throw new IllegalArgumentException("Local wrapping key must contain 32 bytes");
        return key;
    }

    @Override public ProtectedTemplate encrypt(UUID subjectId, UUID versionId, UUID consentId,
                                                String model, String source, float[] vector) {
        byte[] dek = random(32), nonce = random(12), wrapNonce = random(12);
        byte[] plaintext = new byte[vector.length * Float.BYTES];
        ByteBuffer.wrap(plaintext).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().put(vector);
        byte[] aad = aad(subjectId, versionId, consentId, model, source, vector.length);
        try {
            byte[] ciphertext = crypt(Cipher.ENCRYPT_MODE, dek, nonce, aad, plaintext);
            byte[] wrapped = crypt(Cipher.ENCRYPT_MODE, keys.get(activeVersion), wrapNonce, aad, dek);
            return new ProtectedTemplate(ciphertext,
                    ByteBuffer.allocate(12 + wrapped.length).put(wrapNonce).put(wrapped).array(), nonce, activeVersion);
        } finally {
            Arrays.fill(dek, (byte) 0);
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    @Override public float[] decrypt(UUID subjectId, Template template) {
        var material = template.material();
        byte[] key = keys.get(material.keyVersion());
        if (key == null) throw new IllegalStateException("Unknown template key version");
        byte[] aad = aad(subjectId, template.id(), template.consentId(), template.modelVersion(), template.source(), template.dimension());
        byte[] wrapped = material.wrappedDek();
        byte[] dek = crypt(Cipher.DECRYPT_MODE, key, Arrays.copyOf(wrapped, 12), aad,
                Arrays.copyOfRange(wrapped, 12, wrapped.length));
        byte[] plaintext = null;
        try {
            plaintext = crypt(Cipher.DECRYPT_MODE, dek, material.nonce(), aad, material.ciphertext());
            if (plaintext.length != template.dimension() * Float.BYTES) throw new IllegalStateException("Invalid template size");
            float[] vector = new float[template.dimension()];
            ByteBuffer.wrap(plaintext).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(vector);
            return vector;
        } finally {
            Arrays.fill(dek, (byte) 0);
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    private byte[] random(int length) { byte[] value = new byte[length]; random.nextBytes(value); return value; }
    private static byte[] aad(UUID subject, UUID version, UUID consent, String model, String source, int dimension) {
        return (subject + "\n" + version + "\n" + consent + "\n" + model + "\n" + source + "\n" + dimension)
                .getBytes(StandardCharsets.UTF_8);
    }
    private static byte[] crypt(int mode, byte[] key, byte[] nonce, byte[] aad, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(aad);
            return cipher.doFinal(input);
        } catch (Exception exception) {
            throw new IllegalStateException("Template encryption operation failed");
        }
    }
}
