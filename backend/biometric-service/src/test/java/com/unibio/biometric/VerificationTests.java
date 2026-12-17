package com.unibio.biometric;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.biometric.application.BiometricLifecycleService;
import com.unibio.biometric.application.ConsentDocument;
import com.unibio.biometric.application.VerificationService;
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
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.spec.SecretKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.unibio.biometric.domain.BiometricException.Code.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VerificationTests {
    private static final Instant INITIAL = Instant.parse("2026-12-17T08:00:00Z");
    private static final Actor ACTOR = new Actor(UUID.randomUUID(), "a".repeat(64), INITIAL.plusSeconds(3600), "mock.issuer", "mock-subject", "MOCK");
    private static final Cookie COOKIE = new Cookie("__Host-unibio", "s".repeat(43));
    private static final String DIGEST = "d".repeat(43), MODEL = "synthetic-fixture-v1", PAD = "synthetic-sequence-v1";
    private final AtomicReference<Instant> now = new AtomicReference<>(INITIAL);
    @Autowired VerificationService verifications;
    @Autowired BiometricLifecycleService lifecycle;
    @Autowired ConsentDocument document;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean SessionIdentityPort identity;
    @MockitoBean EnrollmentPhotoPort photos;
    @MockitoBean BiometricEnginePort engine;
    @MockitoBean Clock clock;

    @BeforeEach void setup() {
        for (String table : List.of("audit", "verifications", "enrollments", "template_versions", "consents", "profiles")) jdbc.update("DELETE FROM biometric." + table);
        reset(identity, photos, engine, clock);
        now.set(INITIAL);
        when(clock.instant()).thenAnswer(call -> now.get());
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(identity.resolve(COOKIE.getValue())).thenReturn(Optional.of(ACTOR));
        when(photos.get(any())).thenReturn(new EnrollmentPhotoPort.Photo(new byte[]{1}, "MOCK"));
        when(engine.modelInfo()).thenReturn(new BiometricEnginePort.ModelInfo(MODEL, PAD, 2, "MOCK"));
        when(engine.extract(any(), any())).thenAnswer(call -> new BiometricEnginePort.Extracted(new float[]{1, 0}, true, MODEL, "MOCK"));
        when(engine.evaluate(any(), any(), any())).thenReturn(new BiometricEnginePort.Presentation("PASS", PAD, "MOCK"));
        when(engine.compare(any(), any(), any(), any())).thenReturn(new BiometricEnginePort.Comparison(1, MODEL, "MOCK"));
    }

    @Test void verificationRequiresCurrentConsentAndActiveTemplate() {
        assertCode(() -> create(UUID.randomUUID()), NO_CONSENT);
        lifecycle.grant(ACTOR, true, ConsentDocument.VERSION, document.hash());
        assertCode(() -> create(UUID.randomUUID()), PROFILE_REQUIRED);
        verifyNoInteractions(engine);
    }

    @Test void captureIssuesOpaqueGrantAndConsumeSignsBoundDispatchOnlyOnce() {
        enroll(); UUID operation = UUID.randomUUID();
        var challenge = create(operation);
        var verified = capture(challenge);
        assertThat(verified.state()).isEqualTo("VERIFIED");
        assertThat(verified.grantRef()).hasSize(43).isNotEqualTo(challenge.challenge());
        assertThat(verified.grantExpiresAt()).isEqualTo(INITIAL.plusSeconds(30));
        assertThat(jdbc.queryForObject("SELECT grant_hash FROM biometric.verifications", String.class)).isNotEqualTo(verified.grantRef());
        var dispatch = consume(verified, operation);
        var decoder = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(Base64.getDecoder().decode(
                "bG9jYWwtZGlzcGF0Y2gtYXNzZXJ0aW9uLWtleS0zMi1ieXRlcw=="), "HmacSHA256")).build();
        decoder.setJwtValidator(jwt -> OAuth2TokenValidatorResult.success());
        var jwt = decoder.decode(dispatch.assertion());
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("biometric-service");
        assertThat(jwt.getAudience()).containsExactly("mirea-integration-service");
        assertThat(jwt.getSubject()).isEqualTo(ACTOR.subjectId().toString());
        assertThat(jwt.getClaimAsString("operation_id")).isEqualTo(operation.toString());
        assertThat(jwt.getClaimAsString("operation_digest")).isEqualTo(DIGEST);
        assertThat(jwt.getClaimAsString("purpose")).isEqualTo("attendance.dispatch.intent");
        assertThat(jwt.getClaimAsString("environment")).isEqualTo("mock");
        assertThat(jwt.getClaimAsString("session_binding")).isEqualTo(ACTOR.sessionBinding());
        assertThat(jwt.getClaimAsString("template_version")).isEqualTo(lifecycle.status(ACTOR).activeVersionId().toString());
        assertThat(jwt.getId()).isEqualTo(verified.id().toString());
        assertThat(jwt.getExpiresAt()).isEqualTo(INITIAL.plusSeconds(15));
        assertCode(() -> consume(verified, operation), CHALLENGE_CONSUMED);
        assertThat(verifications.status(ACTOR, verified.id()).grantRef()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.audit WHERE event = 'GRANT_CONSUMED'", Integer.class)).isEqualTo(1);
    }

    @Test void operationReplayIsIdempotentButChangedDigestOrSessionConflicts() {
        enroll(); UUID operation = UUID.randomUUID();
        var challenge = create(operation);
        assertThat(create(operation)).isEqualTo(challenge);
        assertCode(() -> verifications.create(ACTOR, operation, "x".repeat(43), INITIAL.plusSeconds(60)), IDEMPOTENCY_CONFLICT);
        assertCode(() -> verifications.create(otherSession(), operation, DIGEST, INITIAL.plusSeconds(60)), IDEMPOTENCY_CONFLICT);
        var verified = capture(challenge);
        assertCode(() -> verifications.consume(ACTOR, verified.id(), verified.grantRef(), UUID.randomUUID(), DIGEST), IDEMPOTENCY_CONFLICT);
        assertCode(() -> verifications.consume(ACTOR, verified.id(), verified.grantRef(), operation, "x".repeat(43)), IDEMPOTENCY_CONFLICT);
        assertCode(() -> verifications.consume(ACTOR, verified.id(), "x".repeat(43), operation, DIGEST), CHALLENGE_INVALID);
        assertCode(() -> verifications.consume(otherSession(), verified.id(), verified.grantRef(), operation, DIGEST), CHALLENGE_INVALID);
        assertThat(consume(verified, operation).assertion()).isNotBlank();
    }

    @Test void padAndMismatchNeverProduceGrantAndFailuresAreBounded() {
        enroll(); var challenge = create(UUID.randomUUID());
        when(engine.evaluate(any(), any(), any())).thenReturn(new BiometricEnginePort.Presentation("INCONCLUSIVE", PAD, "MOCK"));
        assertThat(capture(challenge).grantRef()).isNull();
        when(engine.evaluate(any(), any(), any())).thenReturn(new BiometricEnginePort.Presentation("PASS", PAD, "MOCK"));
        when(engine.compare(any(), any(), any(), any())).thenReturn(new BiometricEnginePort.Comparison(0, MODEL, "MOCK"));
        for (int i = 0; i < 4; i++) assertThat(capture(challenge).grantRef()).isNull();
        assertThat(verifications.status(ACTOR, challenge.id()).state()).isEqualTo("REJECTED");
        assertCode(() -> capture(challenge), CHALLENGE_CONSUMED);
        assertThat(lifecycle.status(ACTOR).state()).isEqualTo("ACTIVE");
    }

    @Test void expiryBeforeAndDuringCaptureAndBeforeConsumeFailsClosed() {
        enroll(); var challenge = create(UUID.randomUUID());
        now.set(INITIAL.plusSeconds(60));
        assertCode(() -> capture(challenge), CHALLENGE_EXPIRED);
        now.set(INITIAL); var slow = create(UUID.randomUUID());
        doAnswer(call -> { now.set(INITIAL.plusSeconds(60)); return new BiometricEnginePort.Presentation("PASS", PAD, "MOCK"); })
                .when(engine).evaluate(any(), any(), any());
        assertCode(() -> capture(slow), CHALLENGE_EXPIRED);
        now.set(INITIAL);
        doReturn(new BiometricEnginePort.Presentation("PASS", PAD, "MOCK")).when(engine).evaluate(any(), any(), any());
        UUID operation = UUID.randomUUID(); var verified = capture(create(operation));
        now.set(INITIAL.plusSeconds(30));
        assertCode(() -> consume(verified, operation), CHALLENGE_EXPIRED);
    }

    @Test void consentRevocationCancelsPendingVerificationAndUnconsumedGrant() {
        UUID consent = enroll(); var pending = create(UUID.randomUUID());
        UUID operation = UUID.randomUUID(); var verified = capture(create(operation));
        lifecycle.revoke(ACTOR, consent);
        assertThat(verifications.status(ACTOR, pending.id()).state()).isEqualTo("CANCELLED");
        assertThat(verifications.status(ACTOR, verified.id()).grantRef()).isNull();
        assertCode(() -> consume(verified, operation), CHALLENGE_CONSUMED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.verifications WHERE grant_hash IS NOT NULL OR challenge_hash IS NOT NULL", Integer.class)).isZero();
    }

    @Test void deletingAndReenrollingCannotReusePreviousGrant() {
        enroll(); UUID operation = UUID.randomUUID(); var verified = capture(create(operation));
        lifecycle.delete(ACTOR);
        var replacement = lifecycle.start(ACTOR, "replacement");
        lifecycle.capture(ACTOR, replacement.id(), replacement.challenge(), frames());
        assertCode(() -> consume(verified, operation), CHALLENGE_CONSUMED);
    }

    @Test void templateVersionAndConsentExpiryAreCheckedAgainAtConsume() {
        enroll(); UUID operation = UUID.randomUUID(); var verified = capture(create(operation));
        jdbc.update("UPDATE biometric.profiles SET active_version_id = ?", UUID.randomUUID());
        assertCode(() -> consume(verified, operation), PROFILE_VERSION_CONFLICT);
        jdbc.update("UPDATE biometric.profiles SET active_version_id = (SELECT id FROM biometric.template_versions)");
        jdbc.update("UPDATE biometric.consents SET expires_at = ?", java.sql.Timestamp.from(INITIAL));
        assertCode(() -> consume(verified, operation), NO_CONSENT);
    }

    @Test void concurrentConsumeHasExactlyOneWinner() throws Exception {
        enroll(); UUID operation = UUID.randomUUID(); var verified = capture(create(operation));
        var barrier = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<String> call = () -> {
                barrier.await();
                try { consume(verified, operation); return "CONSUMED"; }
                catch (BiometricException exception) { return exception.code().name(); }
            };
            var first = executor.submit(call); var second = executor.submit(call); barrier.countDown();
            assertThat(List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("CONSUMED", "CHALLENGE_CONSUMED");
        }
    }

    @Test void cleanupExpiresPendingAndGrantAndRemovesSecrets() {
        enroll(); create(UUID.randomUUID()); capture(create(UUID.randomUUID()));
        now.set(INITIAL.plusSeconds(30));
        assertThat(verifications.purgeExpired()).isEqualTo(1);
        now.set(INITIAL.plusSeconds(60));
        assertThat(verifications.purgeExpired()).isEqualTo(1);
        assertThat(verifications.purgeExpired()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.verifications WHERE challenge_hash IS NOT NULL OR grant_hash IS NOT NULL", Integer.class)).isZero();
    }

    @Test void creationRateAndDeadlineAreBounded() {
        enroll();
        var shortLived = verifications.create(ACTOR, UUID.randomUUID(), DIGEST, INITIAL.plusSeconds(10));
        assertThat(shortLived.expiresAt()).isEqualTo(INITIAL.plusSeconds(10));
        for (int i = 0; i < 4; i++) create(UUID.randomUUID());
        assertCode(() -> create(UUID.randomUUID()), RATE_LIMITED);
        assertCode(() -> verifications.create(ACTOR, UUID.randomUUID(), DIGEST, INITIAL), INVALID_OPERATION);
        assertCode(() -> verifications.create(ACTOR, UUID.randomUUID(), "invalid", INITIAL.plusSeconds(60)), INVALID_OPERATION);
    }

    @Test void restCaptureRequiresOwnerSessionCsrfAndDoesNotExposeBiometricData() throws Exception {
        enroll(); var challenge = create(UUID.randomUUID());
        String path = "/api/v1/biometrics/verifications/" + challenge.id();
        mvc.perform(post(path + "/capture").cookie(COOKIE).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(get(path).header("X-User-Id", ACTOR.subjectId())).andExpect(status().isUnauthorized());
        var other = new Actor(UUID.randomUUID(), "b".repeat(64), ACTOR.authorizationExpiresAt(), "mock.issuer", "other", "MOCK");
        when(identity.resolve("o".repeat(43))).thenReturn(Optional.of(other));
        mvc.perform(get(path).cookie(new Cookie("__Host-unibio", "o".repeat(43)))).andExpect(status().isNotFound());
        String response = mvc.perform(post(path + "/capture").cookie(COOKIE).with(csrf()).contentType("application/json")
                        .content(mapper.writeValueAsBytes(Map.of("challenge", challenge.challenge(), "frames", frames()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("VERIFIED"))
                .andExpect(jsonPath("$.grantRef").isString()).andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("similarity", "embedding", "operationDigest", "sessionBinding", "ciphertext");
        mvc.perform(post(path + "/consume").cookie(COOKIE).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/biometrics/verifications").cookie(COOKIE).with(csrf())).andExpect(status().isNotFound());
    }

    @Test void changedSourceAndEngineOutageNeverIssueGrant() {
        enroll(); var challenge = create(UUID.randomUUID());
        when(engine.evaluate(any(), any(), any())).thenReturn(new BiometricEnginePort.Presentation("PASS", PAD, "LOCAL_TEST"));
        assertCode(() -> capture(challenge), MODEL_MISMATCH);
        when(engine.evaluate(any(), any(), any())).thenThrow(new BiometricException(DEPENDENCY_UNAVAILABLE));
        assertCode(() -> capture(challenge), DEPENDENCY_UNAVAILABLE);
        assertThat(verifications.status(ACTOR, challenge.id()).grantRef()).isNull();
        var realActor = new Actor(ACTOR.subjectId(), ACTOR.sessionBinding(), ACTOR.authorizationExpiresAt(), "real", "real", "REAL");
        assertCode(() -> verifications.create(realActor, UUID.randomUUID(), DIGEST, INITIAL.plusSeconds(60)), IDENTITY_SOURCE_UNSUPPORTED);
    }

    @Test void wrongChallengeAndSessionCannotReachEngineAndCaptureCannotBeReplayed() {
        enroll(); var challenge = create(UUID.randomUUID());
        assertCode(() -> verifications.capture(ACTOR, challenge.id(), "x".repeat(43), frames()), CHALLENGE_INVALID);
        assertCode(() -> verifications.capture(otherSession(), challenge.id(), challenge.challenge(), frames()), CHALLENGE_INVALID);
        verifyNoInteractions(engine);
        capture(challenge);
        assertCode(() -> capture(challenge), CHALLENGE_CONSUMED);
        verify(engine, times(1)).evaluate(any(), any(), any());
    }

    @Test void authorizationExpiryDuringCaptureCannotIssueGrant() {
        enroll(); var challenge = create(UUID.randomUUID());
        var shortAuthorization = new Actor(ACTOR.subjectId(), ACTOR.sessionBinding(), INITIAL.plusSeconds(1),
                ACTOR.universityIssuer(), ACTOR.externalSubject(), "MOCK");
        doAnswer(call -> { now.set(INITIAL.plusSeconds(1)); return new BiometricEnginePort.Presentation("PASS", PAD, "MOCK"); })
                .when(engine).evaluate(any(), any(), any());
        assertCode(() -> verifications.capture(shortAuthorization, challenge.id(), challenge.challenge(), frames()), AUTH_REQUIRED);
        assertThat(verifications.status(ACTOR, challenge.id()).grantRef()).isNull();
    }

    @Test void oversizedCaptureIsRejectedBeforeEngine() throws Exception {
        enroll(); var challenge = create(UUID.randomUUID());
        mvc.perform(post("/api/v1/biometrics/verifications/" + challenge.id() + "/capture").cookie(COOKIE).with(csrf())
                .contentType("application/json").content(new byte[7 * 1024 * 1024 + 1]))
                .andExpect(status().isPayloadTooLarge());
        verifyNoInteractions(engine);
    }

    @Test void renewalKeepsOldGrantUntilActivationAndCancelsPendingVerification() {
        enroll();
        var operation = UUID.randomUUID();
        var verified = capture(create(operation));
        var pending = create(UUID.randomUUID());
        var version = lifecycle.status(ACTOR).activeVersionId();
        var actor = new Actor(ACTOR.subjectId(), ACTOR.sessionBinding(), ACTOR.authorizationExpiresAt(),
                ACTOR.universityIssuer(), ACTOR.externalSubject(), "MOCK", INITIAL);
        var renewal = lifecycle.startRenewal(actor, "replacement", version);
        assertThat(verifications.status(actor, verified.id()).grantRef()).isEqualTo(verified.grantRef());
        lifecycle.captureRenewal(actor, renewal.id(), renewal.challenge(), frames());
        assertCode(() -> consume(verified, operation), CHALLENGE_CONSUMED);
        assertThat(verifications.status(actor, pending.id()).state()).isEqualTo("CANCELLED");
        assertThat(lifecycle.status(actor).activeVersionId()).isNotEqualTo(version);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM biometric.template_versions WHERE id = ? AND state = 'SUPERSEDED'"
                + " AND ciphertext IS NULL AND wrapped_dek IS NULL AND nonce IS NULL", Integer.class, version)).isEqualTo(1);
    }

    @Test void revokeBeforeFinalAuthorizationCancelsConsumedIntent() {
        var consent = enroll(); var operation = UUID.randomUUID(); var v = capture(create(operation));
        consume(v, operation);
        assertThat(verifications.status(ACTOR, v.id()).state()).isEqualTo("DISPATCH_PENDING");
        var intent = intent(v, operation, consent);
        lifecycle.revoke(ACTOR, consent);
        assertCode(() -> verifications.authorizeDispatch(intent), CHALLENGE_CONSUMED);
        assertThat(auditDispatchCount()).isZero();
    }

    @Test void finalAuthorizationBeforeRevokeIsRecordedButCannotBeReplayed() {
        var consent = enroll(); var operation = UUID.randomUUID(); var v = capture(create(operation));
        consume(v, operation);
        var intent = intent(v, operation, consent);
        verifications.authorizeDispatch(intent);
        lifecycle.revoke(ACTOR, consent);
        assertThat(verifications.status(ACTOR, v.id()).state()).isEqualTo("DISPATCH_AUTHORIZED");
        assertCode(() -> verifications.authorizeDispatch(intent), CHALLENGE_CONSUMED);
        assertThat(auditDispatchCount()).isOne();
    }

    @Test void renewalAndDeleteInvalidateConsumedButNotYetAuthorizedIntent() {
        var consent = enroll(); var operation = UUID.randomUUID(); var v = capture(create(operation));
        consume(v, operation);
        var first = intent(v, operation, consent);
        var actor = new Actor(ACTOR.subjectId(), ACTOR.sessionBinding(), ACTOR.authorizationExpiresAt(),
                ACTOR.universityIssuer(), ACTOR.externalSubject(), "MOCK", INITIAL);
        var renewal = lifecycle.startRenewal(actor, "replacement", first.versionId());
        lifecycle.captureRenewal(actor, renewal.id(), renewal.challenge(), frames());
        assertCode(() -> verifications.authorizeDispatch(first), CHALLENGE_CONSUMED);

        var secondOp = UUID.randomUUID(); var second = capture(create(secondOp)); consume(second, secondOp);
        var secondIntent = intent(second, secondOp, consent);
        lifecycle.delete(ACTOR);
        assertCode(() -> verifications.authorizeDispatch(secondIntent), CHALLENGE_CONSUMED);
        assertThat(auditDispatchCount()).isZero();
    }

    @Test void finalAuthorizationDoesNotDependOnTokenTtlAloneAndChecksTuple() throws Exception {
        var consent = enroll(); var operation = UUID.randomUUID(); var v = capture(create(operation));
        consume(v, operation);
        var intent = intent(v, operation, consent);
        for (var invalid : java.util.List.of(
                new VerificationService.DispatchIntent(v.id(), ACTOR.subjectId(), operation, DIGEST,
                        "b".repeat(64), intent.versionId(), consent, "mock"),
                new VerificationService.DispatchIntent(v.id(), ACTOR.subjectId(), operation, "e".repeat(43),
                        ACTOR.sessionBinding(), intent.versionId(), consent, "mock"),
                new VerificationService.DispatchIntent(v.id(), ACTOR.subjectId(), operation, DIGEST,
                        ACTOR.sessionBinding(), UUID.randomUUID(), consent, "mock"))) {
            assertCode(() -> verifications.authorizeDispatch(invalid), IDEMPOTENCY_CONFLICT);
        }
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CountDownLatch(1);
            java.util.concurrent.Callable<String> call = () -> {
                barrier.await();
                try { verifications.authorizeDispatch(intent); return "AUTHORIZED"; }
                catch (BiometricException error) { return error.code().name(); }
            };
            var first = pool.submit(call); var second = pool.submit(call);
            barrier.countDown();
            assertThat(List.of(first.get(8, TimeUnit.SECONDS), second.get(8, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("AUTHORIZED", "CHALLENGE_CONSUMED");
        }
        assertThat(auditDispatchCount()).isOne();
    }

    @Test void expiredPendingIntentCannotBeAuthorizedAfterRestartOrCleanup() {
        var consent = enroll(); var operation = UUID.randomUUID(); var v = capture(create(operation));
        consume(v, operation);
        now.set(INITIAL.plusSeconds(15));
        assertCode(() -> verifications.authorizeDispatch(intent(v, operation, consent)), CHALLENGE_EXPIRED);
        assertThat(verifications.purgeExpired()).isOne();
        assertThat(verifications.status(ACTOR, v.id()).state()).isEqualTo("EXPIRED");
    }

    private VerificationService.DispatchIntent intent(VerificationService.View v, UUID operation, UUID consent) {
        return new VerificationService.DispatchIntent(v.id(), ACTOR.subjectId(), operation, DIGEST,
                ACTOR.sessionBinding(), lifecycle.status(ACTOR).activeVersionId(), consent, "mock");
    }

    private int auditDispatchCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM biometric.audit WHERE event = 'DISPATCH_AUTHORIZED'", Integer.class);
    }

    private UUID enroll() {
        var consent = lifecycle.grant(ACTOR, true, ConsentDocument.VERSION, document.hash());
        var enrollment = lifecycle.start(ACTOR, "initial");
        lifecycle.capture(ACTOR, enrollment.id(), enrollment.challenge(), frames());
        clearInvocations(engine);
        return consent.id();
    }
    private VerificationService.View create(UUID operation) { return verifications.create(ACTOR, operation, DIGEST, now.get().plusSeconds(60)); }
    private VerificationService.View capture(VerificationService.View challenge) { return verifications.capture(ACTOR, challenge.id(), challenge.challenge(), frames()); }
    private VerificationService.Dispatch consume(VerificationService.View verified, UUID operation) { return verifications.consume(ACTOR, verified.id(), verified.grantRef(), operation, DIGEST); }
    private static List<byte[]> frames() { return List.of(new byte[]{1}); }
    private static Actor otherSession() { return new Actor(ACTOR.subjectId(), "c".repeat(64), ACTOR.authorizationExpiresAt(), ACTOR.universityIssuer(), ACTOR.externalSubject(), "MOCK"); }
    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation, BiometricException.Code code) {
        assertThatThrownBy(operation).isInstanceOf(BiometricException.class).hasMessage(code.name());
    }
}
