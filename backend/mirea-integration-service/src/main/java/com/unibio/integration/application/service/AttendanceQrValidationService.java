package com.unibio.integration.application.service;

import com.unibio.integration.application.port.in.ValidateAttendanceQrUseCase;
import com.unibio.integration.application.port.out.AttendanceQrParserPort;
import com.unibio.integration.domain.exception.InvalidQrCodeException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class AttendanceQrValidationService implements ValidateAttendanceQrUseCase {
    static final String DEMO_QR = "UNIBIO-DEMO-LECTURE-01";
    private final AttendanceQrParserPort parser;

    @Override public String fingerprint(String qrPayload) {
        if (qrPayload == null || qrPayload.length() > 4096) throw new InvalidQrCodeException("Invalid QR length");
        String token = DEMO_QR.equals(qrPayload) ? DEMO_QR : parser.parse(qrPayload).value().toLowerCase(Locale.ROOT);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) { throw new IllegalStateException("SHA-256 is required"); }
    }
}
