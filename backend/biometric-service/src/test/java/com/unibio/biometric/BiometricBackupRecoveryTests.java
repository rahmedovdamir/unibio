package com.unibio.biometric;

import com.unibio.biometric.application.BiometricLifecycleService;
import com.unibio.biometric.application.ConsentDocument;
import com.unibio.biometric.application.VerificationService;
import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.BiometricRevocationLedger;
import com.unibio.biometric.application.port.EnrollmentPhotoPort;
import com.unibio.biometric.bootstrap.BiometricLedgerRecovery;
import com.unibio.biometric.domain.Actor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:biometric-recovery-only;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@DirtiesContext
class BiometricBackupRecoveryTests {
    private static final Instant NOW = Instant.parse("2026-12-17T08:00:00Z");
    private static final String MODEL = "test-model", PAD = "test-pad", DIGEST = "d".repeat(43);
    private static Path directory;
    private static Path tape;
    @Autowired JdbcTemplate db;
    @Autowired DataSource datasource;
    @Autowired BiometricLifecycleService lifecycle;
    @Autowired VerificationService verifications;
    @Autowired BiometricLedgerRecovery recovery;
    @Autowired BiometricRevocationLedger ledger;
    @Autowired ConsentDocument policy;
    @MockitoBean BiometricEnginePort engine;
    @MockitoBean EnrollmentPhotoPort photos;
    @MockitoBean Clock clock;

    @DynamicPropertySource
    static void enableSeparateFileLedger(DynamicPropertyRegistry props) throws IOException {
        directory = Files.createTempDirectory("unibio-revocation-recovery-");
        tape = Files.writeString(directory.resolve("ledger.ndjson"), "UNIBIO-MOCK-LEDGER-1\n");
        Files.setPosixFilePermissions(tape, PosixFilePermissions.fromString("rw-------"));
        props.add("biometric.ledger-file", tape::toString);
    }

    @BeforeEach void fixtures() {
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(photos.get(any())).thenReturn(new EnrollmentPhotoPort.Photo(new byte[]{1}, "MOCK"));
        when(engine.modelInfo()).thenReturn(new BiometricEnginePort.ModelInfo(MODEL, PAD, 2, "MOCK"));
        when(engine.extract(any(), eq(MODEL))).thenAnswer(call -> new BiometricEnginePort.Extracted(new float[]{1, 0}, true, MODEL, "MOCK"));
        when(engine.evaluate(any(), any(), eq(PAD))).thenReturn(new BiometricEnginePort.Presentation("PASS", PAD, "MOCK"));
        when(engine.compare(any(), any(), eq(MODEL), eq("MOCK"))).thenReturn(new BiometricEnginePort.Comparison(1, MODEL, "MOCK"));
    }

    @Test void restoringActualOlderDatabaseScriptCannotResurrectAnOldGrant() throws Exception {
        try (var connection = datasource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).startsWith("jdbc:h2:mem:biometric-recovery-only");
        }
        var actor = actor();
        lifecycle.grant(actor, true, ConsentDocument.VERSION, policy.hash());
        activate(actor, "original");
        UUID profile = lifecycle.status(actor).profileId();
        UUID operation = UUID.randomUUID();
        var grant = grant(actor, operation);
        Path backup = directory.resolve("backup.sql");
        // Снимок БД содержит активный эталон и grant, но независимый ledger не входит в него.
        db.execute("SCRIPT TO '" + backup.toString().replace("'", "''") + "'");
        try {
            lifecycle.delete(actor);
            assertThat(ledger.entries(profile)).hasSize(1);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.revocation_replay_receipts WHERE profile_id = ?",
                    Integer.class, profile)).isEqualTo(1);
            ledger.closeGate();
            db.execute("DROP ALL OBJECTS");
            db.execute("RUNSCRIPT FROM '" + backup.toString().replace("'", "''") + "'");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE profile_id = ? AND ciphertext IS NOT NULL",
                    Integer.class, profile)).isEqualTo(1);
            assertThatThrownBy(() -> verifications.consume(actor, grant.id(), grant.grantRef(), operation, DIGEST))
                    .hasMessage("DEPENDENCY_UNAVAILABLE");
            recovery.replay();
            recovery.replay();
            assertThatThrownBy(() -> verifications.consume(actor, grant.id(), grant.grantRef(), operation, DIGEST))
                    .hasMessage("CHALLENGE_CONSUMED");
            assertThat(lifecycle.status(actor).activeVersionId()).isNull();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE profile_id = ? AND wrapped_dek IS NOT NULL",
                    Integer.class, profile)).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.revocation_replay_receipts WHERE profile_id = ?",
                    Integer.class, profile)).isEqualTo(1);

            activate(actor, "explicit-fresh");
            UUID newVersion = lifecycle.status(actor).activeVersionId();
            recovery.replay();
            assertThat(lifecycle.status(actor).activeVersionId()).isEqualTo(newVersion);
        } finally {
            Files.deleteIfExists(backup);
        }
    }

    @Test void forcedExternalConsentRevocationStillAppliesIfDatabaseMutationWasLost() {
        var actor = actor();
        var consent = lifecycle.grant(actor, true, ConsentDocument.VERSION, policy.hash());
        activate(actor, "before-crash");
        var profile = lifecycle.status(actor).profileId();
        UUID operation = UUID.randomUUID();
        var grant = grant(actor, operation);
        // Имитируем остановку после fsync tape, до первого изменения live-БД.
        ledger.append(profile, actor.subjectId(), consent.id(), BiometricRevocationLedger.Kind.REVOKE, NOW);
        assertThatThrownBy(() -> verifications.consume(actor, grant.id(), grant.grantRef(), operation, DIGEST))
                .hasMessage("CHALLENGE_CONSUMED");
        assertThat(lifecycle.status(actor).state()).isEqualTo("REVOKED");
        assertThat(lifecycle.status(actor).consentState()).isEqualTo("REVOKED");
    }

    private VerificationService.View grant(Actor actor, UUID operation) {
        var check = verifications.create(actor, operation, DIGEST, NOW.plusSeconds(60));
        return verifications.capture(actor, check.id(), check.challenge(), List.of(new byte[]{1}));
    }

    private void activate(Actor actor, String key) {
        var pending = lifecycle.start(actor, key);
        lifecycle.capture(actor, pending.id(), pending.challenge(), List.of(new byte[]{1}));
    }

    private static Actor actor() {
        return new Actor(UUID.randomUUID(), "a".repeat(64), NOW.plusSeconds(1800), "mock.issuer", "fixture", "MOCK");
    }

    @AfterAll static void removeSyntheticTape() throws IOException {
        if (tape != null) Files.deleteIfExists(tape);
        if (directory != null) Files.deleteIfExists(directory);
    }
}
