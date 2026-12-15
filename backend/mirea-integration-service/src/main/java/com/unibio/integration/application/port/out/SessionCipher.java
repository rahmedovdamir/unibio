package com.unibio.integration.application.port.out;

import java.util.Map;
import java.util.UUID;

public interface SessionCipher {

    byte[] encrypt(UUID userId, Map<String, String> credentials);

    Map<String, String> decrypt(UUID userId, byte[] ciphertext);

    String keyRef();
}

