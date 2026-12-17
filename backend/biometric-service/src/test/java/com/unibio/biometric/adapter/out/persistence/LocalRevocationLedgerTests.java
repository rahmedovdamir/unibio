package com.unibio.biometric.adapter.out.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.unibio.biometric.application.port.BiometricRevocationLedger;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

class LocalRevocationLedgerTests {
    @TempDir Path temp;

    @Test void aForcedEntrySurvivesReopeningAWriterAndRequiresReplay() throws Exception {
        var path = temp.resolve("durable.ndjson");
        var json = new ObjectMapper().registerModule(new JavaTimeModule());
        Files.writeString(path, "UNIBIO-MOCK-LEDGER-1\n");
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        UUID profile = UUID.randomUUID(), subject = UUID.randomUUID();
        BiometricRevocationLedger.Entry durable;
        var writer = new LocalRevocationLedger(json, "local", path.toString(), false, "");
        try {
            assertThatThrownBy(() -> writer.append(profile, subject, null, BiometricRevocationLedger.Kind.DELETE, Instant.now()))
                    .isInstanceOf(IllegalStateException.class);
            writer.openGate();
            durable = writer.append(profile, subject, null, BiometricRevocationLedger.Kind.DELETE, Instant.now()).orElseThrow();
        } finally { writer.close(); }
        var checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
        var reopened = new LocalRevocationLedger(json, "local", path.toString(), true, checksum);
        try {
            assertThat(reopened.entries(profile)).containsExactly(durable);
            assertThatThrownBy(reopened::requireReady).hasMessage("DEPENDENCY_UNAVAILABLE");
        } finally { reopened.close(); }
    }

    @Test void restoreFailsClosedIfTapeIsMissingStaleOrDamaged() throws Exception {
        var json = new ObjectMapper();
        var path = temp.resolve("ledger.ndjson");
        assertThatThrownBy(() -> new LocalRevocationLedger(json, "local", "", true, ""))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new LocalRevocationLedger(json, "local", path.toString(), true, "a".repeat(64)))
                .isInstanceOf(IllegalStateException.class);
        Files.writeString(path, "UNIBIO-MOCK-LEDGER-1\n");
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        assertThatThrownBy(() -> new LocalRevocationLedger(json, "local", path.toString(), true, "a".repeat(64)))
                .isInstanceOf(IllegalStateException.class);
        var checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
        var valid = new LocalRevocationLedger(json, "local", path.toString(), true, checksum);
        try {
            assertThat(valid.enabled()).isTrue();
            assertThatThrownBy(valid::requireReady).hasMessage("DEPENDENCY_UNAVAILABLE");
            assertThatThrownBy(() -> new LocalRevocationLedger(json, "local", path.toString(), false, ""))
                    .isInstanceOf(IllegalStateException.class);
        } finally { valid.close(); }
        Files.writeString(path, "UNIBIO-MOCK-LEDGER-1\ntruncated-write");
        assertThatThrownBy(() -> new LocalRevocationLedger(json, "local", path.toString(), false, ""))
                .isInstanceOf(IllegalStateException.class);
    }
}
