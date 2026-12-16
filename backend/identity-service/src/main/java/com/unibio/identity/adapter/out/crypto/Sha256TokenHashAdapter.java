package com.unibio.identity.adapter.out.crypto;

import com.unibio.identity.application.port.out.TokenHashPort;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Component
public class Sha256TokenHashAdapter implements TokenHashPort {

    @Override
    public String hash(String token) {
        if (token == null) {
            throw new IllegalArgumentException("token must not be null");
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required", exception);
        }
    }
}
