package com.unibio.integration.domain.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.UUID;

public final class AttendanceOperationDigest {
    private AttendanceOperationDigest() {
    }

    public static String of(UUID operationId, UUID userId, String qrPayload) {
        try {
            String canonical = operationId + "\n" + userId + "\n" + qrPayload;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required", exception);
        }
    }
}
