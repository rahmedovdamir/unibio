package com.unibio.biometric.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface BiometricRevocationLedger {
    enum Kind { DELETE, REVOKE }

    record Entry(UUID id, UUID profileId, UUID subjectId, UUID consentId, Kind kind, Instant occurredAt) {
        @Override public String toString() { return "RevocationEntry[kind=" + kind + "]"; }
    }

    boolean enabled();
    Optional<Entry> append(UUID profile, UUID subject, UUID consent, Kind kind, Instant now);
    List<Entry> entries(UUID profile);
    Set<UUID> profiles();
    void requireReady();
    void closeGate();
    void openGate();
}
