package com.unibio.biometric;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.biometric.application.BiometricLifecycleService;
import com.unibio.biometric.application.ConsentDocument;
import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.EnrollmentPhotoPort;
import com.unibio.biometric.application.port.SessionIdentityPort;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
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

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BiometricLifecycleTests {
    private static final String BASE = "/api/v1/biometrics";
    private static final String MODEL = "synthetic-fixture-v1", PAD = "synthetic-sequence-v1";
    private static final Instant INITIAL = Instant.parse("2026-12-16T08:00:00Z");
    private static final UUID SUBJECT = UUID.fromString("5f123f84-20c4-4ca2-9f62-99f9f5750001");
    private static final Actor ACTOR = new Actor(SUBJECT, "a".repeat(64), INITIAL.plusSeconds(7200), "mock.issuer", "mock-subject", "MOCK");
    private static final Actor MFA_ACTOR = new Actor(SUBJECT, ACTOR.sessionBinding(), ACTOR.authorizationExpiresAt(),
            ACTOR.universityIssuer(), ACTOR.externalSubject(), "MOCK", INITIAL);
    private static final Cookie COOKIE = new Cookie("__Host-unibio", "s".repeat(43));
    private static final Cookie OTHER_COOKIE = new Cookie("__Host-unibio", "o".repeat(43));
    private static final Actor OTHER = new Actor(UUID.randomUUID(), "b".repeat(64), INITIAL.plusSeconds(7200), "mock.issuer", "other", "MOCK");
    private final AtomicReference<Instant> now = new AtomicReference<>(INITIAL);
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired ConsentDocument document;
    @Autowired BiometricLifecycleService lifecycle;
    @MockitoBean SessionIdentityPort identity;
    @MockitoBean EnrollmentPhotoPort photos;
    @MockitoBean BiometricEnginePort engine;
    @MockitoBean Clock clock;

    @Test void photoUsesOnlyAuthenticatedPulseAccount() throws Exception {
        mvc.perform(get(BASE + "/me/photo")).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/me/photo").cookie(COOKIE)).andExpect(status().isNotFound());
        verifyNoInteractions(photos);
        var pulse = new Actor(SUBJECT, ACTOR.sessionBinding(), ACTOR.authorizationExpiresAt(),
                "urn:unibio:provider:pulse", "fixture-pulse-account", "PULSE");
        when(identity.resolve(COOKIE.getValue())).thenReturn(Optional.of(pulse));
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 1};
        when(photos.get(pulse)).thenReturn(new EnrollmentPhotoPort.Photo(jpeg, "PULSE"));
        mvc.perform(get(BASE + "/me/photo").cookie(COOKIE)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentType("image/jpeg")).andExpect(content().bytes(jpeg));
        verify(photos).get(pulse);
    }

    @Test void pulseStatusIsAvailableWithoutAcceptingMockConsent() {
        var pulse = new Actor(UUID.randomUUID(), "c".repeat(64), INITIAL.plusSeconds(60),
                "urn:unibio:provider:pulse", "fixture-pulse-account", "PULSE");
        assertThat(lifecycle.status(pulse).source()).isEqualTo("PULSE");
        assertThatThrownBy(() -> lifecycle.grant(pulse, true, ConsentDocument.VERSION, document.hash()))
                .isInstanceOf(com.unibio.biometric.domain.BiometricException.class)
                .hasMessage("IDENTITY_SOURCE_UNSUPPORTED");
        verifyNoInteractions(photos, engine);
    }

    @BeforeEach void setup() {
        for (String table : List.of("audit", "verifications", "enrollments", "template_versions", "consents", "profiles")) jdbc.update("DELETE FROM biometric." + table);
        reset(identity, photos, engine, clock);
        now.set(INITIAL);
        when(clock.instant()).thenAnswer(call -> now.get());
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(identity.resolve(COOKIE.getValue())).thenReturn(Optional.of(ACTOR));
        when(identity.resolve(OTHER_COOKIE.getValue())).thenReturn(Optional.of(OTHER));
        when(photos.get(any())).thenReturn(new EnrollmentPhotoPort.Photo(bytes("sdo-source-only"), "MOCK"));
        when(engine.modelInfo()).thenReturn(new BiometricEnginePort.ModelInfo(MODEL, PAD, 512, "MOCK"));
        when(engine.extract(any(), any())).thenAnswer(call -> {
            String image = new String((byte[]) call.getArgument(0), StandardCharsets.UTF_8);
            float[] vector = new float[512];
            vector[image.equals("other-face") ? 1 : 0] = 1;
            return new BiometricEnginePort.Extracted(vector, !image.equals("bad-quality"), MODEL, "MOCK");
        });
        when(engine.evaluate(any(), any(), any())).thenAnswer(call -> {
            List<byte[]> frames = call.getArgument(0);
            String input = new String(frames.getFirst(), StandardCharsets.UTF_8);
            String decision = input.equals("pad-fail") ? "FAIL" : input.equals("inconclusive") ? "INCONCLUSIVE" : "PASS";
            return new BiometricEnginePort.Presentation(decision, PAD, "MOCK");
        });
        when(engine.compare(any(), any(), any(), any())).thenAnswer(call -> {
            float[] a = call.getArgument(0), b = call.getArgument(1);
            float score = 0;
            for (int i = 0; i < a.length; i++) score += a[i] * b[i];
            return new BiometricEnginePort.Comparison(score, MODEL, "MOCK");
        });
    }

    @Test void registrationRequiresConsentPadAndMatchAndStoresNoPlaintext() throws Exception {
        grant();
        JsonNode enrollment = start("first");
        assertThat(enrollment.get("state").asText()).isEqualTo("PENDING_CONFIRMATION");
        mvc.perform(get(BASE + "/me").cookie(COOKIE)).andExpect(jsonPath("$.activeVersionId").isEmpty());
        byte[] ciphertext = jdbc.queryForObject("SELECT ciphertext FROM biometric.template_versions", byte[].class);
        byte[] wrapped = jdbc.queryForObject("SELECT wrapped_dek FROM biometric.template_versions", byte[].class);
        assertThat(ciphertext).hasSize(512 * 4 + 16);
        assertThat(wrapped).hasSize(60);
        assertThat(new String(ciphertext, StandardCharsets.ISO_8859_1)).doesNotContain("sdo-source-only");
        JsonNode result = capture(enrollment, "camera");
        assertThat(result.get("state").asText()).isEqualTo("ACTIVE");
        String response = mvc.perform(get(BASE + "/me").cookie(COOKIE)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("ACTIVE")).andExpect(jsonPath("$.consentState").value("VALID"))
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("embedding", "similarity", "sessionBinding", "camera", "sdo-source-only", "wrappedDek");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.audit WHERE event = 'PROFILE_ACTIVATED'", Integer.class)).isEqualTo(1);
    }

    @Test void noConsentMeansNoPhotoOrEngineCall() throws Exception {
        mvc.perform(post(BASE + "/enrollments").cookie(COOKIE).with(csrf()).header("Idempotency-Key", "one"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NO_CONSENT"));
        verifyNoInteractions(photos, engine);
    }

    @Test void onlyCurrentDocumentAndExplicitAcceptanceCanCreateMockConsent() throws Exception {
        for (var body : List.of(Map.of("accepted", false, "version", ConsentDocument.VERSION, "documentHash", document.hash()),
                Map.of("accepted", true, "version", "old-version", "documentHash", document.hash()))) {
            mvc.perform(post(BASE + "/consents").cookie(COOKIE).with(csrf()).contentType("application/json")
                    .content(mapper.writeValueAsBytes(body))).andExpect(status().isBadRequest());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.consents", Integer.class)).isZero();
    }

    @Test void currentConsentAndEnrollmentAreIdempotent() throws Exception {
        String id = grant().get("id").asText();
        assertThat(grant().get("id").asText()).isEqualTo(id);
        JsonNode first = start("same-key"), repeat = start("same-key");
        assertThat(repeat).isEqualTo(first);
        verify(photos, times(1)).get(any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.template_versions", Integer.class)).isEqualTo(1);
    }

    @Test void failedPadMismatchAndQualityKeepProfileInactive() throws Exception {
        grant(); var enrollment = start("capture-failures");
        for (String input : List.of("pad-fail", "inconclusive", "other-face", "bad-quality")) {
            assertThat(capture(enrollment, input).get("state").asText()).isEqualTo("PENDING_CONFIRMATION");
        }
        mvc.perform(get(BASE + "/me").cookie(COOKIE)).andExpect(jsonPath("$.activeVersionId").isEmpty());
        var last = capture(enrollment, "other-face");
        assertThat(last.get("state").asText()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT ciphertext FROM biometric.template_versions", byte[].class)).isNull();
        assertThat(jdbc.queryForObject("SELECT wrapped_dek FROM biometric.template_versions", byte[].class)).isNull();
    }

    @Test void anotherUserAndAnotherSessionCannotCompleteEnrollment() throws Exception {
        grant(); var enrollment = start("bound");
        mvc.perform(post(capturePath(enrollment)).cookie(OTHER_COOKIE).with(csrf()).contentType("application/json")
                .content(captureBody(enrollment, "camera"))).andExpect(status().isNotFound());
        when(identity.resolve(COOKIE.getValue())).thenReturn(Optional.of(new Actor(SUBJECT, "c".repeat(64),
                ACTOR.authorizationExpiresAt(), ACTOR.universityIssuer(), ACTOR.externalSubject(), "MOCK")));
        mvc.perform(post(capturePath(enrollment)).cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(captureBody(enrollment, "camera"))).andExpect(status().isBadRequest());
        verify(engine, never()).evaluate(any(), any(), any());
    }

    @Test void expiredAndReplayedChallengesCannotActivateTwice() throws Exception {
        grant(); var enrollment = start("replay"); capture(enrollment, "camera");
        mvc.perform(post(capturePath(enrollment)).cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(captureBody(enrollment, "camera"))).andExpect(status().isConflict());
        lifecycle.delete(ACTOR);
        var expired = start("expired"); now.set(INITIAL.plusSeconds(60));
        mvc.perform(post(capturePath(expired)).cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(captureBody(expired, "camera"))).andExpect(status().isGone());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE ciphertext IS NOT NULL", Integer.class)).isZero();
    }

    @Test void expiryDuringEngineCallErasesCandidateInsteadOfActivating() throws Exception {
        grant(); var enrollment = start("slow");
        doAnswer(call -> {
            now.set(INITIAL.plusSeconds(60));
            return new BiometricEnginePort.Presentation("PASS", PAD, "MOCK");
        }).when(engine).evaluate(any(), any(), any());
        mvc.perform(post(capturePath(enrollment)).cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(captureBody(enrollment, "camera"))).andExpect(status().isGone());
        assertThat(jdbc.queryForObject("SELECT ciphertext FROM biometric.template_versions", byte[].class)).isNull();
    }

    @Test void revokeAndDeleteRemoveLiveTemplateKeys() throws Exception {
        var consent = grant(); var enrollment = start("revoke"); capture(enrollment, "camera");
        mvc.perform(post(BASE + "/consents/" + consent.get("id").asText() + "/revoke").cookie(OTHER_COOKIE).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(post(BASE + "/consents/" + consent.get("id").asText() + "/revoke").cookie(COOKIE).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get(BASE + "/me").cookie(COOKIE)).andExpect(jsonPath("$.state").value("REVOKED"));
        assertThat(jdbc.queryForObject("SELECT wrapped_dek FROM biometric.template_versions", byte[].class)).isNull();
        mvc.perform(delete(BASE + "/me").cookie(COOKIE).with(csrf())).andExpect(status().isAccepted());
        mvc.perform(get(BASE + "/me").cookie(COOKIE)).andExpect(jsonPath("$.state").value("NOT_REGISTERED"));
    }

    @Test void openCvSourceCannotUseSyntheticConsentOrBypassPad() throws Exception {
        grant();
        when(engine.modelInfo()).thenReturn(new BiometricEnginePort.ModelInfo("sface", "unavailable", 128, "LOCAL_TEST"));
        mvc.perform(post(BASE + "/enrollments").cookie(COOKIE).with(csrf()).header("Idempotency-Key", "opencv"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("SOURCE_MISMATCH"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.template_versions", Integer.class)).isZero();
    }

    @Test void cleanupErasesExpiredPendingAndActiveMaterial() throws Exception {
        grant(); start("cleanup"); now.set(INITIAL.plusSeconds(61));
        assertThat(lifecycle.purgeExpired()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT ciphertext FROM biometric.template_versions", byte[].class)).isNull();
        assertThat(lifecycle.purgeExpired()).isZero();
        var active = start("active-expiry"); capture(active, "camera");
        jdbc.update("UPDATE biometric.template_versions SET expires_at = ? WHERE state = 'ACTIVE'", java.sql.Timestamp.from(now.get()));
        assertThat(lifecycle.purgeExpired()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE wrapped_dek IS NOT NULL", Integer.class)).isZero();
    }

    @Test void renewalRequiresFreshMfaCurrentVersionAndOriginalSession() throws Exception {
        grant(); capture(start("registered"), "camera");
        UUID version = lifecycle.status(ACTOR).activeVersionId();
        var path = BASE + "/renewals";
        byte[] body = mapper.writeValueAsBytes(Map.of("expectedActiveVersionId", version));
        mvc.perform(post(path).cookie(COOKIE).with(csrf()).header("Idempotency-Key", "renew")
                .contentType("application/json").content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
        when(identity.resolve(COOKIE.getValue())).thenReturn(Optional.of(MFA_ACTOR));
        var response = mvc.perform(post(path).cookie(COOKIE).with(csrf()).header("Idempotency-Key", "renew")
                .contentType("application/json").content(body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.state").value("PENDING_CONFIRMATION")).andReturn().getResponse().getContentAsString();
        var renewal = mapper.readTree(response);
        mvc.perform(get(path + "/" + renewal.get("id").asText()).cookie(OTHER_COOKIE)).andExpect(status().isNotFound());
        assertThat(lifecycle.status(ACTOR).activeVersionId()).isEqualTo(version);
        assertThatThrownBy(() -> lifecycle.startRenewal(MFA_ACTOR, "renew", UUID.randomUUID()))
                .hasMessage("IDEMPOTENCY_CONFLICT");
        assertThatThrownBy(() -> lifecycle.startRenewal(MFA_ACTOR, "wrong-version", UUID.randomUUID()))
                .hasMessage("PROFILE_VERSION_CONFLICT");
        assertThatThrownBy(() -> lifecycle.startRenewal(MFA_ACTOR, "parallel", version))
                .hasMessage("ENROLLMENT_IN_PROGRESS");
        now.set(INITIAL.plusSeconds(300));
        assertThatThrownBy(() -> lifecycle.startRenewal(MFA_ACTOR, "expired-mfa", version))
                .hasMessage("STEP_UP_REQUIRED");
    }

    @Test void renewalRejectsAProbeThatMatchesCandidateButNotOriginalAndPreservesOriginal() throws Exception {
        grant(); capture(start("registered"), "camera");
        UUID version = lifecycle.status(ACTOR).activeVersionId();
        when(photos.get(any())).thenReturn(new EnrollmentPhotoPort.Photo(bytes("other-face"), "MOCK"));
        var renewal = lifecycle.startRenewal(MFA_ACTOR, "different-photo", version);
        for (int i = 0; i < 5; i++) {
            var result = lifecycle.captureRenewal(MFA_ACTOR, renewal.id(), renewal.challenge(), List.of(bytes("other-face")));
            assertThat(result.code()).isEqualTo("FACE_MISMATCH");
            assertThat(result.state()).isEqualTo(i == 4 ? "FAILED" : "PENDING_CONFIRMATION");
        }
        assertThat(lifecycle.status(ACTOR).activeVersionId()).isEqualTo(version);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE state = 'FAILED'"
                + " AND wrapped_dek IS NULL AND ciphertext IS NULL AND nonce IS NULL", Integer.class)).isEqualTo(1);
    }

    @Test void renewalExpirySchedulerAndLazyCleanupKeepCurrentTemplate() throws Exception {
        grant(); capture(start("registered"), "camera");
        UUID version = lifecycle.status(ACTOR).activeVersionId();
        var lazy = lifecycle.startRenewal(MFA_ACTOR, "lazy-expiry", version);
        now.set(INITIAL.plusSeconds(60));
        assertThatThrownBy(() -> lifecycle.captureRenewal(MFA_ACTOR, lazy.id(), lazy.challenge(), List.of(bytes("camera"))))
                .hasMessage("CHALLENGE_EXPIRED");
        assertThat(lifecycle.status(ACTOR).activeVersionId()).isEqualTo(version);
        var scheduled = lifecycle.startRenewal(MFA_ACTOR, "scheduler-expiry", version);
        now.set(INITIAL.plusSeconds(120));
        assertThat(lifecycle.purgeExpired()).isEqualTo(1);
        assertThat(lifecycle.renewal(MFA_ACTOR, scheduled.id()).state()).isEqualTo("EXPIRED");
        assertThat(lifecycle.status(ACTOR).activeVersionId()).isEqualTo(version);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE ciphertext IS NOT NULL", Integer.class))
                .isEqualTo(1);
    }

    @Test void renewalAndDeleteSerializeWithoutResurrectingTemplate() throws Exception {
        grant(); capture(start("registered"), "camera");
        var renewal = lifecycle.startRenewal(MFA_ACTOR, "delete-race", lifecycle.status(ACTOR).activeVersionId());
        var gate = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var capture = executor.submit(() -> {
                gate.await();
                try { return lifecycle.captureRenewal(MFA_ACTOR, renewal.id(), renewal.challenge(), List.of(bytes("camera"))).state(); }
                catch (BiometricException error) { return error.code().name(); }
            });
            var delete = executor.submit(() -> {
                gate.await();
                lifecycle.delete(ACTOR);
                return true;
            });
            gate.countDown();
            assertThat(capture.get(10, TimeUnit.SECONDS)).isIn("ACTIVE", "CHALLENGE_CONSUMED");
            assertThat(delete.get(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(lifecycle.status(ACTOR).activeVersionId()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE wrapped_dek IS NOT NULL", Integer.class))
                .isZero();
    }

    @Test void allMutationsNeedCsrfAndIdentityHeadersCannotAuthenticate() throws Exception {
        mvc.perform(post(BASE + "/consents").cookie(COOKIE).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/me").header("X-User-Id", SUBJECT).header("X-Verified", "true"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/me").cookie(COOKIE, COOKIE)).andExpect(status().isUnauthorized());
    }

    @Test void captureBodyIsBoundedBeforeJsonDecoding() throws Exception {
        grant(); var enrollment = start("large");
        mvc.perform(post(capturePath(enrollment)).cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(new byte[7 * 1024 * 1024 + 1])).andExpect(status().isPayloadTooLarge());
        verify(engine, never()).evaluate(any(), any(), any());
    }

    @Test void concurrentCaptureConsumesChallengeExactlyOnce() throws Exception {
        grant(); var enrollment = start("concurrent");
        UUID id = UUID.fromString(enrollment.get("id").asText());
        String challenge = enrollment.get("challenge").asText();
        var barrier = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<String> capture = () -> {
                barrier.await();
                try { return lifecycle.capture(ACTOR, id, challenge, List.of(bytes("camera"))).state(); }
                catch (BiometricException exception) { return exception.code().name(); }
            };
            var first = executor.submit(capture); var second = executor.submit(capture); barrier.countDown();
            assertThat(List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("ACTIVE", "CHALLENGE_CONSUMED");
        }
        verify(engine, times(1)).evaluate(any(), any(), any());
    }

    @Test void sourceOrModelChangeFailsClosedWithoutActivating() throws Exception {
        grant(); var enrollment = start("model-change");
        doReturn(new BiometricEnginePort.Presentation("PASS", "other-pad", "MOCK"))
                .when(engine).evaluate(any(), any(), any());
        mvc.perform(post(capturePath(enrollment)).cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(captureBody(enrollment, "camera"))).andExpect(status().isConflict());
        mvc.perform(get(BASE + "/me").cookie(COOKIE)).andExpect(jsonPath("$.state").value("PENDING_CONFIRMATION"));
    }

    @Test void replacementOfActiveProfileRequiresSeparateRenewalFlow() throws Exception {
        grant(); var enrollment = start("active"); capture(enrollment, "camera");
        mvc.perform(post(BASE + "/enrollments").cookie(COOKIE).with(csrf()).header("Idempotency-Key", "replace"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_ACTIVE"));
        verify(photos, times(1)).get(any());
    }

    @Test void revokingPendingConsentCancelsChallengeAndBlocksFurtherProcessing() throws Exception {
        var consent = grant(); var enrollment = start("pending-revoke");
        lifecycle.revoke(ACTOR, UUID.fromString(consent.get("id").asText()));
        mvc.perform(post(capturePath(enrollment)).cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(captureBody(enrollment, "camera"))).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT ciphertext FROM biometric.template_versions", byte[].class)).isNull();
        verify(engine, never()).evaluate(any(), any(), any());
    }

    @Test void repeatedNewEnrollmentsHaveABoundedRate() throws Exception {
        grant();
        for (int i = 0; i < 3; i++) { start("attempt-" + i); lifecycle.delete(ACTOR); }
        mvc.perform(post(BASE + "/enrollments").cookie(COOKIE).with(csrf()).header("Idempotency-Key", "fourth"))
                .andExpect(status().isTooManyRequests());
        verify(photos, times(3)).get(any());
    }

    @Test void dependencyOutageIsDistinctFromMissingAuthentication() throws Exception {
        when(identity.resolve(COOKIE.getValue())).thenThrow(new BiometricException(BiometricException.Code.DEPENDENCY_UNAVAILABLE));
        mvc.perform(get(BASE + "/me").cookie(COOKIE)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DEPENDENCY_UNAVAILABLE"));
    }

    @Test void mockConsentCannotAuthorizeRealIdentityData() throws Exception {
        when(identity.resolve(COOKIE.getValue())).thenReturn(Optional.of(new Actor(SUBJECT, ACTOR.sessionBinding(),
                ACTOR.authorizationExpiresAt(), "real-issuer", "real-subject", "REAL")));
        mvc.perform(post(BASE + "/consents").cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(mapper.writeValueAsBytes(Map.of("accepted", true, "version", ConsentDocument.VERSION, "documentHash", document.hash()))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("IDENTITY_SOURCE_UNSUPPORTED"));
        verifyNoInteractions(photos, engine);
    }

    @Test void revokeSerializesWithInFlightActivationAndRemovesItsKeys() throws Exception {
        var consent = grant(); var enrollment = start("revoke-race");
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return new BiometricEnginePort.Presentation("PASS", PAD, "MOCK");
        }).when(engine).evaluate(any(), any(), any());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var capture = executor.submit(() -> lifecycle.capture(ACTOR, UUID.fromString(enrollment.get("id").asText()),
                    enrollment.get("challenge").asText(), List.of(bytes("camera"))));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var revoke = executor.submit(() -> lifecycle.revoke(ACTOR, UUID.fromString(consent.get("id").asText())));
            release.countDown();
            capture.get(5, TimeUnit.SECONDS); revoke.get(5, TimeUnit.SECONDS);
        } finally { release.countDown(); }
        assertThat(lifecycle.status(ACTOR).state()).isEqualTo("REVOKED");
        assertThat(jdbc.queryForObject("SELECT wrapped_dek FROM biometric.template_versions", byte[].class)).isNull();
    }

    private JsonNode grant() throws Exception {
        return mapper.readTree(mvc.perform(post(BASE + "/consents").cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(mapper.writeValueAsBytes(Map.of("accepted", true, "version", ConsentDocument.VERSION, "documentHash", document.hash()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }
    private JsonNode start(String key) throws Exception {
        return mapper.readTree(mvc.perform(post(BASE + "/enrollments").cookie(COOKIE).with(csrf()).header("Idempotency-Key", key))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }
    private JsonNode capture(JsonNode enrollment, String frame) throws Exception {
        return mapper.readTree(mvc.perform(post(capturePath(enrollment)).cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(captureBody(enrollment, frame))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
    private String capturePath(JsonNode enrollment) { return BASE + "/enrollments/" + enrollment.get("id").asText() + "/capture"; }
    private byte[] captureBody(JsonNode enrollment, String frame) throws Exception {
        return mapper.writeValueAsBytes(Map.of("challenge", enrollment.get("challenge").asText(), "frames", List.of(bytes(frame))));
    }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
}
