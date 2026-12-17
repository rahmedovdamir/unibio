package com.unibio.attendance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.attendance.application.AttendanceService;
import com.unibio.attendance.application.AttendanceReconciliation;
import com.unibio.attendance.application.AttemptTransactions;
import com.unibio.attendance.application.port.SessionIdentityPort;
import com.unibio.attendance.application.port.UniversityAttendancePort;
import com.unibio.attendance.application.port.UniversitySchedulePort;
import com.unibio.attendance.application.port.VerificationPort;
import com.unibio.attendance.domain.Actor;
import com.unibio.attendance.domain.AttendanceException;
import com.unibio.attendance.domain.Attempt;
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
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.unibio.attendance.domain.AttendanceException.Code.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AttendanceTests {
    private static final Instant INITIAL = Instant.parse("2026-12-17T08:00:00Z");
    private static final Actor ACTOR = new Actor(UUID.randomUUID(), "a".repeat(64), INITIAL.plusSeconds(3600), "MOCK", "s".repeat(43));
    private static final String QR = "5f123f84-20c4-4ca2-9f62-99f9f5750001", GRANT = "g".repeat(43);
    private static final Cookie COOKIE = new Cookie("__Host-unibio", ACTOR.sessionToken());
    private final AtomicReference<Instant> now = new AtomicReference<>(INITIAL);
    @Autowired AttendanceService attendance;
    @Autowired AttendanceReconciliation reconciliation;
    @Autowired AttemptTransactions transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean SessionIdentityPort identity;
    @MockitoBean UniversityAttendancePort university;
    @MockitoBean VerificationPort verification;
    @MockitoBean UniversitySchedulePort schedule;
    @MockitoBean Clock clock;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM attendance.reconciliation_audit");
        jdbc.update("DELETE FROM attendance.attempts"); jdbc.update("DELETE FROM attendance.subject_locks");
        reset(identity, university, verification, schedule, clock); now.set(INITIAL);
        when(clock.instant()).thenAnswer(call -> now.get()); when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(identity.resolve(ACTOR.sessionToken())).thenReturn(Optional.of(ACTOR));
        when(university.validateQr(any())).thenReturn("f".repeat(64));
        when(verification.create(any(), any())).thenAnswer(call -> {
            Attempt attempt = call.getArgument(1);
            return new VerificationPort.Challenge(attempt.id(), "c".repeat(43), "WAITING_CAPTURE", attempt.expiresAt());
        });
        when(verification.consume(any(), any(), any())).thenReturn(new VerificationPort.Dispatch("signed-assertion", INITIAL.plusSeconds(15)));
        when(university.submit(any(), any(), any())).thenReturn(new UniversityAttendancePort.Result("CONFIRMED", "CONFIRMED", "mock-receipt"));
    }
    @Test void scheduleUsesSessionOwnerAndRejectsBadRangeBeforeRpc() throws Exception {
        String path = "/api/v1/schedule";
        var from = java.time.LocalDate.parse("2026-12-14");
        var to = from.plusDays(30);
        when(schedule.get(ACTOR.subjectId(), from, to)).thenReturn(List.of());
        mvc.perform(get(path).param("from", from.toString()).param("to", to.toString()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(path).cookie(COOKIE).param("from", from.toString()).param("to", from.plusDays(31).toString()))
                .andExpect(status().isBadRequest());
        mvc.perform(get(path).cookie(COOKIE).param("from", "2026-02-29").param("to", to.toString()))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(schedule);
        mvc.perform(get(path).cookie(COOKIE).param("from", from.toString()).param("to", to.toString())
                .param("userId", UUID.randomUUID().toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("MOCK")).andExpect(jsonPath("$.lessons").isArray());
        verify(schedule).get(ACTOR.subjectId(), from, to);
    }

    @Test void reconciliationWaitsForAuthoritativeResultAndDoesNotDispatchAgain() {
        when(university.submit(any(), any(), any())).thenReturn(new UniversityAttendancePort.Result("UNKNOWN", "DISPATCH_UNKNOWN", null));
        var started = start("reconcile");
        assertThat(confirm(started).state()).isEqualTo("UNKNOWN");
        assertThat(reconciliation.reconcile()).isZero();
        assertThat(reconciliation.reconcile()).isZero();
        verify(university, times(1)).lookup(any());
        now.set(INITIAL.plusSeconds(5));
        when(university.lookup(any())).thenAnswer(call -> {
            com.unibio.attendance.application.port.AttemptRepository.Reconciliation request = call.getArgument(0);
            assertThat(request.id()).isEqualTo(started.attempt().id());
            assertThat(request.subjectId()).isEqualTo(ACTOR.subjectId());
            assertThat(request.operationDigest()).isEqualTo(started.attempt().operationDigest());
            return Optional.of(new UniversityAttendancePort.Result("CONFIRMED", "CONFIRMED", "upstream-receipt"));
        });
        assertThat(reconciliation.reconcile()).isEqualTo(1);
        assertThat(attendance.status(ACTOR, started.attempt().id()).state()).isEqualTo("CONFIRMED");
        assertThat(reconciliation.reconcile()).isZero();
        verify(university, times(1)).submit(any(), any(), any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM attendance.reconciliation_audit", Integer.class)).isEqualTo(1);
    }

    @Test void reconciliationNeverGuessesAndBacksOffAfterAnInitialBurst() {
        when(university.submit(any(), any(), any())).thenReturn(new UniversityAttendancePort.Result("UNKNOWN", "DISPATCH_UNKNOWN", null));
        var started = start("bounded-reconcile");
        assertThat(confirm(started).state()).isEqualTo("UNKNOWN");
        for (int i = 0; i < 10; i++) {
            now.set(INITIAL.plusSeconds(180L * i));
            assertThat(reconciliation.reconcile()).isZero();
        }
        assertThat(attendance.status(ACTOR, started.attempt().id()).state()).isEqualTo("UNKNOWN");
        verify(university, times(6)).lookup(any());
        now.set(INITIAL.plusSeconds(7 * 3600L));
        assertThat(reconciliation.reconcile()).isZero();
        verify(university, times(7)).lookup(any());
        verify(university, times(1)).submit(any(), any(), any());
    }

    @Test void confirmedOnlyAfterGrantAndRepeatDoesNotDispatchAgain() {
        var started = start("first");
        assertThat(started.attempt().state()).isEqualTo("WAITING_BIOMETRIC");
        assertThat(started.challenge()).hasSize(43);
        verify(university, never()).submit(any(), any(), any());
        var confirmed = confirm(started);
        assertThat(confirmed.state()).isEqualTo("CONFIRMED");
        assertThat(confirmed.confirmedAt()).isEqualTo(INITIAL);
        assertThat(confirm(started)).isEqualTo(confirmed);
        var order = inOrder(verification, university);
        order.verify(verification).consume(eq(ACTOR), any(), eq(GRANT));
        order.verify(university).submit(any(), eq(QR), eq("signed-assertion"));
        verify(verification, times(1)).consume(any(), any(), any());
        verify(university, times(1)).submit(any(), any(), any());
        assertThat(jdbc.queryForObject("SELECT operation_digest FROM attendance.attempts", String.class)).doesNotContain(QR);
    }
    @Test void sameKeyReturnsSameOperationAndChangedPayloadConflictsEvenAfterCompletion() {
        var first = start("same");
        assertThat(start("same")).isEqualTo(first);
        verify(university, times(1)).validateQr(QR);
        assertCode(() -> attendance.start(ACTOR, "same", UUID.randomUUID().toString()), IDEMPOTENCY_CONFLICT);
        confirm(first);
        assertCode(() -> attendance.confirm(ACTOR, first.attempt().id(), GRANT, UUID.randomUUID().toString()), IDEMPOTENCY_CONFLICT);
        when(university.validateQr(any())).thenThrow(new AttendanceException(DEPENDENCY_UNAVAILABLE));
        assertThat(start("same").attempt().state()).isEqualTo("CONFIRMED");
    }
    @Test void invalidQrAndConsentDenialNeverDispatch() {
        when(university.validateQr(QR)).thenThrow(new AttendanceException(INVALID_QR_FORMAT));
        assertCode(() -> start("bad"), INVALID_QR_FORMAT);
        verifyNoInteractions(verification);
        doReturn("f".repeat(64)).when(university).validateQr(QR);
        doThrow(new AttendanceException(CONSENT_REQUIRED)).when(verification).create(any(), any());
        assertCode(() -> start("consent"), CONSENT_REQUIRED);
        verify(university, never()).submit(any(), any(), any());
    }
    @Test void invalidGrantAndRevocationDoNotSendMutation() {
        var started = start("denied");
        when(verification.consume(any(), any(), any())).thenThrow(new AttendanceException(GRANT_REJECTED));
        assertThat(confirm(started).state()).isEqualTo("REJECTED");
        confirm(started);
        verify(verification, times(1)).consume(any(), any(), any());
        verify(university, never()).submit(any(), any(), any());
    }
    @Test void lostConsumeResponseCancelsWithoutDispatchOrRetry() {
        var started = start("lost-grant");
        when(verification.consume(any(), any(), any())).thenThrow(new AttendanceException(DEPENDENCY_UNAVAILABLE));
        assertThat(confirm(started).state()).isEqualTo("CANCELLED");
        confirm(started);
        verify(verification, times(1)).consume(any(), any(), any());
        verify(university, never()).submit(any(), any(), any());
    }
    @Test void lostDispatchResponseIsUnknownAndBlocksNewAttemptsIncludingDifferentQr() {
        var started = start("timeout");
        when(university.submit(any(), any(), any())).thenThrow(new IllegalStateException("timeout"));
        assertThat(confirm(started).state()).isEqualTo("UNKNOWN");
        assertThat(confirm(started).state()).isEqualTo("UNKNOWN");
        assertCode(() -> attendance.start(ACTOR, "another", UUID.randomUUID().toString()), UNRESOLVED_OPERATION);
        verify(university, times(1)).submit(any(), any(), any());
    }
    @Test void expiredChallengeAndExpiredAssertionCannotDispatch() {
        var started = start("expired"); now.set(INITIAL.plusSeconds(60));
        assertThat(confirm(started).state()).isEqualTo("EXPIRED");
        verify(verification, never()).consume(any(), any(), any());
        now.set(INITIAL); var second = start("expired-assertion");
        when(verification.consume(any(), any(), any())).thenReturn(new VerificationPort.Dispatch("assertion", INITIAL));
        assertThat(confirm(second).state()).isEqualTo("EXPIRED");
        verify(university, never()).submit(any(), any(), any());
    }
    @Test void ownerSessionAndMockSourceAreEnforced() {
        var started = start("owner");
        var other = new Actor(UUID.randomUUID(), "b".repeat(64), ACTOR.authorizationExpiresAt(), "MOCK", "o".repeat(43));
        assertCode(() -> attendance.confirm(other, started.attempt().id(), GRANT, QR), NOT_FOUND);
        var changed = new Actor(ACTOR.subjectId(), "b".repeat(64), ACTOR.authorizationExpiresAt(), "MOCK", "o".repeat(43));
        assertCode(() -> attendance.confirm(changed, started.attempt().id(), GRANT, QR), FORBIDDEN);
        var real = new Actor(ACTOR.subjectId(), ACTOR.sessionBinding(), ACTOR.authorizationExpiresAt(), "REAL", ACTOR.sessionToken());
        assertCode(() -> attendance.start(real, "real", QR), FORBIDDEN);
        verify(verification, never()).consume(any(), any(), any());
    }
    @Test void durableRecoveryDistinguishesAuthorizationFromPossibleDispatch() {
        var authorizing = start("auth-crash");
        transactions.reserve(ACTOR, authorizing.attempt().id(), QR);
        now.set(INITIAL.plusSeconds(15));
        assertThat(transactions.recover()).isEqualTo(1);
        assertThat(attendance.status(ACTOR, authorizing.attempt().id()).state()).isEqualTo("CANCELLED");
        var dispatching = start("dispatch-crash");
        transactions.reserve(ACTOR, dispatching.attempt().id(), QR);
        assertThat(transactions.beginDispatch(ACTOR, dispatching.attempt().id(), INITIAL.plusSeconds(60))).isTrue();
        now.set(INITIAL.plusSeconds(30));
        assertThat(transactions.recover()).isEqualTo(1);
        assertThat(attendance.status(ACTOR, dispatching.attempt().id()).state()).isEqualTo("UNKNOWN");
        assertThat(transactions.recover()).isZero();
        verify(university, never()).submit(any(), any(), any());
    }
    @Test void concurrentConfirmConsumesAndDispatchesExactlyOnce() throws Exception {
        var started = start("race"); var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return new VerificationPort.Dispatch("signed-assertion", INITIAL.plusSeconds(15)); }).when(verification).consume(any(), any(), any());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> confirm(started));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(confirm(started).state()).isEqualTo("AUTHORIZING");
            release.countDown(); assertThat(first.get(5, TimeUnit.SECONDS).state()).isEqualTo("CONFIRMED");
        } finally { release.countDown(); }
        verify(verification, times(1)).consume(any(), any(), any());
        verify(university, times(1)).submit(any(), any(), any());
    }
    @Test void rateIsBoundedAndVerificationDeadlineShortensAttempt() {
        doAnswer(call -> new VerificationPort.Challenge(UUID.randomUUID(), "c".repeat(43), "WAITING_CAPTURE", INITIAL.plusSeconds(10))).when(verification).create(any(), any());
        assertThat(start("short").attempt().expiresAt()).isEqualTo(INITIAL.plusSeconds(10));
        for (int i = 0; i < 4; i++) start("rate-" + i);
        assertCode(() -> start("sixth"), RATE_LIMITED);
    }
    @Test void csrfSessionHeadersAndBodyLimitsAreEnforced() throws Exception {
        String base = "/api/v1/attendance/attempts";
        mvc.perform(post(base).cookie(COOKIE).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(base).header("X-User-Id", ACTOR.subjectId()).with(csrf()).header("Idempotency-Key", "fake")
                .contentType("application/json").content("{}")) .andExpect(status().isUnauthorized());
        mvc.perform(post(base).cookie(COOKIE, COOKIE).with(csrf()).contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(base).cookie(COOKIE).with(csrf()).header("Idempotency-Key", "large").contentType("application/json")
                .content(new byte[16 * 1024 + 1])).andExpect(status().isPayloadTooLarge());
        verifyNoInteractions(verification, university);
    }
    @Test void restReturnsOpaqueAttemptAndServerConfirmedMockResult() throws Exception {
        String base = "/api/v1/attendance/attempts";
        String created = mvc.perform(post(base).cookie(COOKIE).with(csrf()).header("Idempotency-Key", "rest").contentType("application/json")
                .content(mapper.writeValueAsBytes(Map.of("qr_payload", QR)))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("WAITING_BIOMETRIC")).andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(created).get("attempt_id").asText();
        String result = mvc.perform(post(base + "/" + id + "/confirm").cookie(COOKIE).with(csrf()).contentType("application/json")
                .content(mapper.writeValueAsBytes(Map.of("qr_payload", QR, "grant_ref", GRANT))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.source").value("MOCK")).andReturn().getResponse().getContentAsString();
        assertThat(created + result).doesNotContain(QR, ACTOR.sessionToken(), ACTOR.sessionBinding(), "operation_digest", "signed-assertion");
    }
    private AttendanceService.Started start(String key) { return attendance.start(ACTOR, key, QR); }
    private Attempt confirm(AttendanceService.Started started) { return attendance.confirm(ACTOR, started.attempt().id(), GRANT, QR); }
    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation, AttendanceException.Code code) {
        assertThatThrownBy(operation).isInstanceOf(AttendanceException.class).hasMessage(code.name());
    }
}
