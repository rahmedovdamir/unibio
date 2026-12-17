package com.unibio.biometric;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.biometric.application.BiometricLifecycleService;
import com.unibio.biometric.application.ConsentDocument;
import com.unibio.biometric.application.EnrollmentBatches;
import com.unibio.biometric.application.EnrollmentJobProcessor;
import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.EnrollmentJobStore;
import com.unibio.biometric.application.port.EnrollmentPhotoPort;
import com.unibio.biometric.application.port.SessionIdentityPort;
import com.unibio.biometric.domain.Actor;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "biometric.batch-enabled=true", "biometric.batch-worker-enabled=false", "biometric.operator-redrive-enabled=true",
        "spring.datasource.url=jdbc:h2:mem:enrollment-batch;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class EnrollmentBatchTests {
    private static final Instant INITIAL = Instant.parse("2026-12-17T08:00:00Z");
    private static final String MODEL = "synthetic-fixture-v1", PAD = "synthetic-sequence-v1";
    private static final String PATH = "/api/v1/admin/enrollment-batches";
    private final Actor student = actor(Set.of("STUDENT"));
    private final Actor admin = actor(Set.of("ADMIN"));
    private final Actor otherAdmin = actor(Set.of("ADMIN"));
    private final AtomicReference<Instant> now = new AtomicReference<>(INITIAL);
    @Autowired private EnrollmentBatches batches;
    @Autowired private EnrollmentJobStore jobs;
    @Autowired private EnrollmentJobProcessor worker;
    @Autowired private BiometricLifecycleService lifecycle;
    @Autowired private ConsentDocument document;
    @Autowired private JdbcTemplate db;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @MockitoBean Clock clock;
    @MockitoBean BiometricEnginePort engine;
    @MockitoBean EnrollmentPhotoPort photos;
    @MockitoBean SessionIdentityPort identity;

    @BeforeEach void setup() {
        for (String table : List.of("enrollment_jobs", "enrollment_batches", "audit", "verifications", "enrollments",
                "template_versions", "consents", "profiles")) db.update("DELETE FROM biometric." + table);
        now.set(INITIAL);
        reset(clock, engine, identity, photos);
        when(clock.instant()).thenAnswer(call -> now.get());
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(engine.modelInfo()).thenReturn(new BiometricEnginePort.ModelInfo(MODEL, PAD, 2, "MOCK"));
        when(engine.extract(any(), eq(MODEL))).thenAnswer(call -> extracted());
        when(engine.evaluate(any(), any(), eq(PAD))).thenReturn(new BiometricEnginePort.Presentation("PASS", PAD, "MOCK"));
        when(engine.compare(any(), any(), eq(MODEL), eq("MOCK"))).thenReturn(new BiometricEnginePort.Comparison(1, MODEL, "MOCK"));
        when(identity.resolve("s".repeat(43))).thenReturn(Optional.of(student));
        when(identity.resolve("a".repeat(43))).thenReturn(Optional.of(admin));
        when(identity.resolve("o".repeat(43))).thenReturn(Optional.of(otherAdmin));
    }

    @Test void failedJobCanBeRedrivenOnceOnlyByBatchOwnerWithCurrentConsent() throws Exception {
        var consent = lifecycle.grant(student, true, ConsentDocument.VERSION, document.hash());
        var batch = batches.enqueue(admin, "redrive", List.of(student.subjectId()));
        UUID job = db.queryForObject("SELECT id FROM biometric.enrollment_jobs", UUID.class);
        db.update("UPDATE biometric.enrollment_jobs SET state = 'FAILED', attempts = 5 WHERE id = ?", job);
        String url = "/api/v1/admin/operations/batches/" + batch.id() + "/jobs/" + job + "/redrive";
        mvc.perform(post(url).cookie(cookie("a"))).andExpect(status().isForbidden());
        mvc.perform(post(url).cookie(cookie("s")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(url).cookie(cookie("o")).with(csrf())).andExpect(status().isConflict());
        mvc.perform(post(url).cookie(cookie("a")).with(csrf())).andExpect(status().isNoContent());
        db.update("UPDATE biometric.enrollment_jobs SET state = 'FAILED', attempts = 5 WHERE id = ?", job);
        mvc.perform(post(url).cookie(cookie("a")).with(csrf())).andExpect(status().isConflict());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.audit WHERE event = 'BATCH_JOB_REDRIVEN'", Integer.class)).isOne();
        lifecycle.revoke(student, consent.id());
        db.update("UPDATE biometric.enrollment_jobs SET redrive_count = 0 WHERE id = ?", job);
        mvc.perform(post(url).cookie(cookie("a")).with(csrf())).andExpect(status().isConflict());
    }

    @Test void ownerBoundAdmissionStagingAndNormalChallenge() throws Exception {
        lifecycle.grant(student, true, ConsentDocument.VERSION, document.hash());
        byte[] body = json.writeValueAsBytes(Map.of("subjects", List.of(student.subjectId())));
        mvc.perform(post(PATH).cookie(cookie("s")).header("Idempotency-Key", "fixture").with(csrf())
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        String output = mvc.perform(post(PATH).cookie(cookie("a")).header("Idempotency-Key", "fixture").with(csrf())
                .contentType("application/json").content(body)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.states.QUEUED").value(1)).andReturn().getResponse().getContentAsString();
        UUID batch = UUID.fromString(json.readTree(output).get("id").asText());
        mvc.perform(get(PATH + "/" + batch).cookie(cookie("o"))).andExpect(status().isNotFound());
        assertThat(batches.enqueue(admin, "fixture", List.of(student.subjectId())).id()).isEqualTo(batch);
        assertThat(batches.enqueue(admin, "duplicate", List.of(student.subjectId())).states()).isEmpty();
        worker.process(jobs.claim(1, now.get()).getFirst());
        assertThat(batches.status(admin, batch).states()).containsEntry("COMPLETED", 1);
        assertThat(lifecycle.status(student).activeVersionId()).isNull();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE wrapped_dek IS NOT NULL", Integer.class))
                .isEqualTo(1);
        var enrollment = lifecycle.start(student, "own-challenge");
        verifyNoInteractions(photos);
        assertThat(batches.status(admin, batch).states()).containsEntry("ADOPTED", 1);
        assertThat(lifecycle.capture(student, enrollment.id(), enrollment.challenge(), List.of(new byte[]{1})).state()).isEqualTo("ACTIVE");
    }

    @Test void revocationDuringInferenceDiscardsResultAndPreventsUse() {
        var consent = lifecycle.grant(student, true, ConsentDocument.VERSION, document.hash());
        var batch = batches.enqueue(admin, "revocation", List.of(student.subjectId()));
        when(engine.extract(any(), eq(MODEL))).thenAnswer(call -> {
            lifecycle.revoke(student, consent.id());
            return extracted();
        });
        worker.process(jobs.claim(1, now.get()).getFirst());
        assertThat(batches.status(admin, batch.id()).states()).containsEntry("CANCELLED", 1);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.template_versions", Integer.class)).isZero();
    }

    @Test void abandonedLeaseIsReclaimedAndCannotStageTwice() {
        lifecycle.grant(student, true, ConsentDocument.VERSION, document.hash());
        var batch = batches.enqueue(admin, "lease", List.of(student.subjectId()));
        var abandoned = jobs.claim(1, now.get()).getFirst();
        assertThat(jobs.claim(1, now.get())).isEmpty();
        now.set(INITIAL.plusSeconds(31));
        var reclaimed = jobs.claim(1, now.get()).getFirst();
        assertThat(reclaimed.id()).isEqualTo(abandoned.id());
        assertThat(reclaimed.claimId()).isNotEqualTo(abandoned.claimId());
        worker.process(abandoned);
        worker.process(reclaimed);
        worker.process(reclaimed);
        assertThat(batches.status(admin, batch.id()).states()).containsEntry("COMPLETED", 1);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.template_versions", Integer.class)).isEqualTo(1);
        verify(engine, times(1)).extract(any(), eq(MODEL));
    }

    @Test void stagingCannotOutliveCurrentConsent() {
        var consent = lifecycle.grant(student, true, ConsentDocument.VERSION, document.hash());
        db.update("UPDATE biometric.consents SET expires_at = ? WHERE id = ?",
                java.sql.Timestamp.from(INITIAL.plusSeconds(5)), consent.id());
        var batch = batches.enqueue(admin, "short-consent", List.of(student.subjectId()));
        worker.process(jobs.claim(1, now.get()).getFirst());
        assertThat(batches.status(admin, batch.id()).states()).containsEntry("COMPLETED", 1);
        assertThat(db.queryForObject("SELECT expires_at FROM biometric.template_versions", java.sql.Timestamp.class).toInstant())
                .isEqualTo(INITIAL.plusSeconds(5));
        now.set(INITIAL.plusSeconds(5));
        assertThat(jobs.purge(now.get())).isEqualTo(1);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE wrapped_dek IS NOT NULL", Integer.class))
                .isZero();
    }

    @Test void candidateTtlAndDeleteWipeStagedMaterialWithoutActivatingTemplate() {
        lifecycle.grant(student, true, ConsentDocument.VERSION, document.hash());
        var batch = batches.enqueue(admin, "expiry", List.of(student.subjectId()));
        worker.process(jobs.claim(1, now.get()).getFirst());
        now.set(INITIAL.plusSeconds(901));
        assertThat(jobs.purge(now.get())).isEqualTo(1);
        assertThat(jobs.status(admin.subjectId(), batch.id()).orElseThrow().states()).containsEntry("EXPIRED", 1);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE wrapped_dek IS NOT NULL", Integer.class)).isZero();
        lifecycle.delete(student);
        assertThat(jobs.claim(4, now.get())).isEmpty();
    }

    private static BiometricEnginePort.Extracted extracted() {
        return new BiometricEnginePort.Extracted(new float[]{1, 0}, true, MODEL, "MOCK");
    }
    private static Actor actor(Set<String> roles) {
        return new Actor(UUID.randomUUID(), "a".repeat(64), INITIAL.plusSeconds(3600), "mock.issuer", "fixture", "MOCK", INITIAL, roles);
    }
    private static Cookie cookie(String letter) { return new Cookie("__Host-unibio", letter.repeat(43)); }
}
