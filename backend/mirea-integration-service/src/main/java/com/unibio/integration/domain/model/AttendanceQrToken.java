package com.unibio.integration.domain.model;

import com.unibio.integration.domain.exception.InvalidQrCodeException;

import java.util.Objects;
import java.util.regex.Pattern;

public record AttendanceQrToken(String value) {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    public AttendanceQrToken {
        Objects.requireNonNull(value, "value must not be null");
        if (!UUID_PATTERN.matcher(value).matches()) {
            throw new InvalidQrCodeException("QR-код содержит некорректный токен посещаемости");
        }
    }

    @Override
    public String toString() {
        return "AttendanceQrToken[REDACTED]";
    }
}

