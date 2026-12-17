package com.unibio.attendance.application;

import com.unibio.attendance.application.port.AttemptRepository;
import com.unibio.attendance.application.port.UniversityAttendancePort;
import com.unibio.attendance.application.port.VerificationPort;
import com.unibio.attendance.domain.Actor;
import com.unibio.attendance.domain.Attempt;
import com.unibio.attendance.domain.AttendanceException;
import com.unibio.attendance.domain.OperationDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.Optional;

import static com.unibio.attendance.domain.AttendanceException.Code.*;

@Service
@RequiredArgsConstructor
@Transactional
public class AttemptTransactions {
    @org.springframework.beans.factory.annotation.Value("${MIREA_AUTH_MODE:pulse}")
    private String mode = "pulse";
    private final AttemptRepository repository;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Value("${ATTENDANCE_READ_ONLY:true}")
    private boolean readOnly;

    public Optional<Attempt> replay(Actor actor, String key, String qr) {
        repository.lockSubject(actor.subjectId());
        requireActor(actor);
        return repository.findKey(actor.subjectId(), OperationDigest.key(key)).map(attempt -> {
            requireBinding(actor, attempt, qr);
            return expire(attempt);
        });
    }

    public Attempt prepare(Actor actor, String key, String qr, String fingerprint) {
        repository.lockSubject(actor.subjectId());
        requireActor(actor);
        var existing = repository.findKey(actor.subjectId(), OperationDigest.key(key)).orElse(null);
        if (existing != null) { requireBinding(actor, existing, qr); return expire(existing); }
        UUID id = UUID.randomUUID();
        requireNoUnresolved(actor, id);
        Instant now = Instant.now(clock);
        if (repository.recent(actor.subjectId(), now.minusSeconds(60)) >= 5) throw new AttendanceException(RATE_LIMITED);
        var attempt = new Attempt(id, actor.subjectId(), actor.sessionBinding(), OperationDigest.key(key),
                OperationDigest.of(id, actor.subjectId(), qr), fingerprint, "WAITING_BIOMETRIC", null,
                now.plusSeconds(60), null, null, null);
        repository.insert(attempt, now);
        return attempt;
    }
    public Attempt attach(Actor actor, UUID id, VerificationPort.Challenge challenge) {
        var attempt = locked(actor, id);
        if (!"WAITING_BIOMETRIC".equals(attempt.state())) return attempt;
        if (attempt.verificationId() != null && !attempt.verificationId().equals(challenge.id())) throw new AttendanceException(DEPENDENCY_UNAVAILABLE);
        Instant expires = challenge.expiresAt().isBefore(attempt.expiresAt()) ? challenge.expiresAt() : attempt.expiresAt();
        repository.challenge(id, challenge.id(), expires);
        return expire(repository.find(actor.subjectId(), id).orElseThrow());
    }
    public Attempt status(Actor actor, UUID id) { return locked(actor, id); }

    public record Reservation(Attempt attempt, boolean acquired) {}
    public Reservation reserve(Actor actor, UUID id, String qr) {
        var attempt = locked(actor, id);
        requireBinding(actor, attempt, qr);
        if (!"WAITING_BIOMETRIC".equals(attempt.state())) return new Reservation(attempt, false);
        if (attempt.verificationId() == null) throw new AttendanceException(GRANT_REJECTED);
        requireNoUnresolved(actor, id);
        boolean acquired = repository.transition(id, "WAITING_BIOMETRIC", "AUTHORIZING", null, Instant.now(clock));
        return new Reservation(repository.find(actor.subjectId(), id).orElseThrow(), acquired);
    }
    public boolean beginDispatch(Actor actor, UUID id, Instant assertionExpiry) {
        var attempt = locked(actor, id);
        Instant now = Instant.now(clock);
        if (!now.isBefore(attempt.expiresAt()) || !now.isBefore(assertionExpiry)) {
            repository.transition(id, "AUTHORIZING", "EXPIRED", "CHALLENGE_EXPIRED", now);
            return false;
        }
        return repository.transition(id, "AUTHORIZING", "DISPATCHING", null, now);
    }
    public Attempt authorizationFailed(Actor actor, UUID id, boolean uncertain, String code) {
        repository.lockSubject(actor.subjectId());
        repository.transition(id, "AUTHORIZING", uncertain ? "CANCELLED" : "REJECTED", code, Instant.now(clock));
        return repository.find(actor.subjectId(), id).orElseThrow();
    }
    public Attempt finish(Actor actor, UUID id, UniversityAttendancePort.Result result) {
        repository.lockSubject(actor.subjectId());
        repository.finish(id, result, Instant.now(clock));
        return repository.find(actor.subjectId(), id).orElseThrow();
    }
    public int recover() { return repository.recover(Instant.now(clock)); }

    private Attempt locked(Actor actor, UUID id) {
        repository.lockSubject(actor.subjectId());
        requireActor(actor);
        var attempt = repository.find(actor.subjectId(), id).orElseThrow(() -> new AttendanceException(NOT_FOUND));
        if (!attempt.sessionBinding().equals(actor.sessionBinding())) throw new AttendanceException(FORBIDDEN);
        return expire(attempt);
    }
    private Attempt expire(Attempt attempt) {
        if ("WAITING_BIOMETRIC".equals(attempt.state()) && !Instant.now(clock).isBefore(attempt.expiresAt())) {
            repository.transition(attempt.id(), "WAITING_BIOMETRIC", "EXPIRED", "CHALLENGE_EXPIRED", Instant.now(clock));
            return repository.find(attempt.subjectId(), attempt.id()).orElseThrow();
        }
        return attempt;
    }
    private void requireNoUnresolved(Actor actor, UUID exceptId) {
        if (repository.unresolved(actor.subjectId(), exceptId)) throw new AttendanceException(UNRESOLVED_OPERATION);
    }
    private void requireBinding(Actor actor, Attempt attempt, String qr) {
        if (!attempt.sessionBinding().equals(actor.sessionBinding())
                || !attempt.operationDigest().equals(OperationDigest.of(attempt.id(), actor.subjectId(), qr))) throw new AttendanceException(IDEMPOTENCY_CONFLICT);
    }
    public void requireScheduleActor(Actor actor) {
        if (!Instant.now(clock).isBefore(actor.authorizationExpiresAt())) throw new AttendanceException(AUTH_REQUIRED);
        if (!java.util.Set.of("MOCK", "PULSE").contains(actor.source())) throw new AttendanceException(FORBIDDEN);
    }

    public void requireActor(Actor actor) {
        if (readOnly) throw new AttendanceException(FORBIDDEN);
        if (!Instant.now(clock).isBefore(actor.authorizationExpiresAt())) throw new AttendanceException(AUTH_REQUIRED);
        if (!mode.equalsIgnoreCase(actor.source())) throw new AttendanceException(FORBIDDEN);
    }
}
