package com.unibio.attendance.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

public final class OperationDigest {
    private OperationDigest() {}
    public static String of(UUID operationId, UUID subjectId, String qrPayload) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(operationId + "\n" + subjectId + "\n" + qrPayload));
    }
    public static String key(String value) { return HexFormat.of().formatHex(sha256(value)); }
    private static byte[] sha256(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException("SHA-256 is required"); }
    }
}
