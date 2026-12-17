package com.unibio.biometric.application;

import com.unibio.biometric.application.port.EnrollmentJobStore;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static com.unibio.biometric.domain.BiometricException.Code.*;

@Service
@RequiredArgsConstructor
public class EnrollmentBatches {
    static final String MOCK_MODEL = "synthetic-fixture-v1";
    private final EnrollmentJobStore jobs;
    private final ConsentDocument consent;
    private final Clock clock;

    public EnrollmentJobStore.Summary enqueue(Actor actor, String key, List<UUID> requested) {
        requireAdmin(actor);
        if (key == null || !key.matches("[A-Za-z0-9_-]{1,128}") || requested == null || requested.isEmpty()
                || requested.size() > 500 || requested.stream().anyMatch(java.util.Objects::isNull)) {
            throw new BiometricException(INVALID_CAPTURE);
        }
        var owners = requested.stream().distinct().sorted().toList();
        if (owners.size() != requested.size()) throw new BiometricException(INVALID_CAPTURE);
        return jobs.enqueue(actor.subjectId(), digest(key), digest(owners.toString()), owners, MOCK_MODEL,
                ConsentDocument.VERSION, consent.hash(), clock.instant());
    }

    public EnrollmentJobStore.Summary status(Actor actor, UUID batchId) {
        requireAdmin(actor);
        return jobs.status(actor.subjectId(), batchId).orElseThrow(() -> new BiometricException(NOT_FOUND));
    }

    private void requireAdmin(Actor actor) {
        OperatorAccess.requireMockAdmin(actor, clock.instant());
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is required");
        }
    }
}
