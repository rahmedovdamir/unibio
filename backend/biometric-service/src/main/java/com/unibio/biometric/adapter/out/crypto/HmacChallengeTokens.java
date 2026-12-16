package com.unibio.biometric.adapter.out.crypto;

import com.unibio.biometric.application.port.ChallengeTokens;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

@Component
public class HmacChallengeTokens implements ChallengeTokens {
    private final byte[] key;
    public HmacChallengeTokens(@Value("${biometric.challenge-key}") String encodedKey) {
        key = Base64.getDecoder().decode(encodedKey);
        if (key.length < 32) throw new IllegalArgumentException("Challenge signing key is too short");
    }
    @Override public String issue(UUID id, String binding) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    mac.doFinal((id + "\n" + binding).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) { throw new IllegalStateException("Cannot issue enrollment challenge"); }
    }
    @Override public String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) { throw new IllegalStateException("SHA-256 is required"); }
    }
}
