package com.unibio.biometric.application;

import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.BiometricLifecycleEvents;
import com.unibio.biometric.application.port.BiometricRevocationLedger;
import com.unibio.biometric.application.port.BiometricRepository;
import com.unibio.biometric.application.port.ChallengeTokens;
import com.unibio.biometric.application.port.EnrollmentPhotoPort;
import com.unibio.biometric.application.port.EnrollmentJobStore;
import com.unibio.biometric.application.port.TemplateCipher;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.biometric.domain.Consent;
import com.unibio.biometric.domain.Enrollment;
import com.unibio.biometric.domain.Profile;
import com.unibio.biometric.domain.Template;
import lombok.RequiredArgsConstructor;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.unibio.biometric.domain.BiometricException.Code.*;
import static com.unibio.biometric.application.CaptureVerifier.requireTemplate;

@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = BiometricException.class)
public class BiometricLifecycleService {
    private static final String PENDING = "PENDING_CONFIRMATION";
    private static final long MFA_MAX_AGE_SECONDS = 300;
    private final BiometricRepository repository;
    private final BiometricLifecycleEvents events;
    private final EnrollmentJobStore jobs;
    private final BiometricRevocationLedger ledger;
    private final EnrollmentPhotoPort photos;
    private final BiometricEnginePort engine;
    private final CaptureVerifier captures;
    private final TemplateCipher cipher;
    private final ChallengeTokens tokens;
    private final ConsentDocument document;
    private final Clock clock;
    private final MeterRegistry metrics;

    @org.springframework.beans.factory.annotation.Value("${BIOMETRIC_PULSE_LOCAL_TEST_ENABLED:false}")
    private boolean pulseLocalTest;

    public record EnrollmentView(UUID id, String state, Instant expiresAt, int remainingAttempts,
                                 String challenge, String code, String source) {
        @Override public String toString() { return "EnrollmentView[id=" + id + ", state=" + state + "]"; }
    }
    public record ProfileView(UUID profileId, String state, UUID activeVersionId, UUID consentId, String consentState, String source) {}

    public Consent grant(Actor actor, boolean accepted, String version, String hash) {
        requireActor(actor);
        if (!actor.source().equals(document.source())) throw new BiometricException(IDENTITY_SOURCE_UNSUPPORTED);
        document.verify(accepted, version, hash);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        var existing = repository.latestConsent(actor.subjectId()).orElse(null);
        Instant now = Instant.now(clock);
        if (existing != null && existing.validAt(now) && currentPolicy(existing)) return existing;
        if ("ACTIVE".equals(profile.state()) || PENDING.equals(profile.state())) {
            repository.clear(profile, "REVOKED", "CANCELLED");
        }
        var consent = new Consent(UUID.randomUUID(), actor.subjectId(), version, hash,
                ("PULSE".equals(actor.source()) ? "pulse-web-receipt:" : "mock-receipt:") + UUID.randomUUID(), now, now.plusSeconds(365L * 24 * 60 * 60), null);
        repository.insertConsent(consent);
        jobs.allow(profile.id());
        repository.audit(actor.subjectId(), "CONSENT_GRANTED", consent.id(), now);
        return consent;
    }

    public EnrollmentView start(Actor actor, String idempotencyKey) {
        return start(actor, idempotencyKey, null);
    }

    public EnrollmentView startRenewal(Actor actor, String idempotencyKey, UUID expectedVersionId) {
        requireActor(actor);
        if (expectedVersionId == null) throw new BiometricException(INVALID_CAPTURE);
        return start(actor, idempotencyKey, expectedVersionId);
    }

    private EnrollmentView start(Actor actor, String idempotencyKey, UUID expectedVersionId) {
        requireActor(actor);
        boolean renewal = expectedVersionId != null;
        if (renewal) requireFreshMfa(actor);
        if (idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9_-]{1,128}")) throw new BiometricException(INVALID_CAPTURE);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        var consent = consent(actor);
        var existing = repository.findByKey(profile.id(), idempotencyKey).orElse(null);
        if (existing != null) {
            if (!existing.sessionBinding().equals(actor.sessionBinding())
                    || !java.util.Objects.equals(existing.previousVersionId(), expectedVersionId)) {
                throw new BiometricException(IDEMPOTENCY_CONFLICT);
            }
            return view(existing, PENDING.equals(existing.state()), null, actor.source());
        }
        Template previous = renewal ? requireActiveVersion(actor, profile, consent, expectedVersionId) : null;
        if (!renewal && "ACTIVE".equals(profile.state())) throw new BiometricException(ALREADY_ACTIVE);
        if (profile.pendingEnrollmentId() != null) throw new BiometricException(ENROLLMENT_IN_PROGRESS);
        if (repository.recentEnrollmentRequests(profile.id(), Instant.now(clock).minusSeconds(60)) >= 3) throw new BiometricException(RATE_LIMITED);
        repository.audit(actor.subjectId(), "ENROLLMENT_REQUESTED", profile.id(), Instant.now(clock));
        if (!renewal) {
            var staged = jobs.candidate(profile.id(), consent.id(), Instant.now(clock));
            if (staged.isPresent()) {
                var ready = staged.get().template();
                Instant now = Instant.now(clock);
                requireActor(actor);
                requireConsent(consent, now);
                if (!now.isBefore(ready.expiresAt())) throw new BiometricException(CHALLENGE_EXPIRED);
                // Realm/session связывается только в обычном пользовательском запросе, не у worker.
                UUID id = UUID.randomUUID();
                var enrollment = new Enrollment(id, profile.id(), consent.id(), actor.sessionBinding(), idempotencyKey,
                        tokens.hash(challenge(id, actor.sessionBinding(), false)), ready.id(), null, PENDING,
                        earliest(now.plusSeconds(60), ready.expiresAt(), consent.expiresAt()), 0);
                repository.adopt(profile, enrollment, now);
                jobs.adopted(staged.get().jobId());
                repository.audit(actor.subjectId(), "ENROLLMENT_STARTED", id, now);
                return view(enrollment, true, null, actor.source());
            }
        }
        var photo = photos.get(actor);
        var model = engine.modelInfo();
        boolean mock = "MOCK".equals(actor.source()) && "MOCK".equals(photo.source()) && "MOCK".equals(model.source());
        boolean local = pulseLocalTest && "PULSE".equals(actor.source()) && "PULSE".equals(photo.source())
                && "LOCAL_TEST".equals(model.source()) && model.dimension() == 128
                && model.padModelVersion().startsWith("minifasnet-v2-");
        if (!mock && !local) throw new BiometricException(SOURCE_MISMATCH);
        if (previous != null && (!previous.modelVersion().equals(model.modelVersion())
                || !previous.padModelVersion().equals(model.padModelVersion())
                || previous.dimension() != model.dimension())) throw new BiometricException(MODEL_MISMATCH);
        if (photo.image().length == 0 || photo.image().length > 1024 * 1024) throw new BiometricException(PHOTO_UNAVAILABLE);
        var extracted = engine.extract(photo.image(), model.modelVersion());
        requireTemplate(extracted, model.modelVersion(), model.source(), model.dimension());
        Instant now = Instant.now(clock);
        requireActor(actor);
        requireConsent(consent, now);
        if (renewal) {
            requireFreshMfa(actor);
            requireActiveVersion(actor, profile, consent, expectedVersionId);
        }
        UUID id = UUID.randomUUID(), versionId = UUID.randomUUID();
        Instant expires = now.plusSeconds(60);
        if (renewal) expires = earliest(expires, actor.mfaVerifiedAt().plusSeconds(MFA_MAX_AGE_SECONDS),
                previous.expiresAt(), consent.expiresAt());
        String challenge = challenge(id, actor.sessionBinding(), renewal);
        var enrollment = new Enrollment(id, profile.id(), consent.id(), actor.sessionBinding(), idempotencyKey,
                tokens.hash(challenge), versionId, expectedVersionId, PENDING, expires, 0);
        var protectedTemplate = cipher.encrypt(actor.subjectId(), versionId, consent.id(), model.modelVersion(),
                model.source(), extracted.embedding());
        var template = new Template(versionId, profile.id(), consent.id(), model.modelVersion(), model.padModelVersion(),
                model.dimension(), model.source(), protectedTemplate, PENDING, expires);
        repository.start(profile, enrollment, template, now);
        repository.audit(actor.subjectId(), renewal ? "RENEWAL_STARTED" : "ENROLLMENT_STARTED", id, now);
        return view(enrollment, true, null, actor.source());
    }

    public EnrollmentView capture(Actor actor, UUID enrollmentId, String challenge, List<byte[]> frames) {
        return capture(actor, enrollmentId, challenge, frames, false);
    }

    public EnrollmentView captureRenewal(Actor actor, UUID enrollmentId, String challenge, List<byte[]> frames) {
        return capture(actor, enrollmentId, challenge, frames, true);
    }

    private EnrollmentView capture(Actor actor, UUID enrollmentId, String challenge, List<byte[]> frames, boolean renewal) {
        requireActor(actor);
        if (challenge == null || !challenge.matches("[A-Za-z0-9_-]{43}")) throw new BiometricException(CHALLENGE_INVALID);
        CaptureVerifier.requireFrames(frames);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        var enrollment = enrollment(profile, enrollmentId, renewal);
        if (renewal && !enrollment.sessionBinding().equals(actor.sessionBinding())) throw new BiometricException(NOT_FOUND);
        enrollment.requirePending(actor, tokens.hash(challenge), Instant.now(clock));
        var consent = consent(actor);
        if (!consent.id().equals(enrollment.consentId())) throw new BiometricException(NO_CONSENT);
        var template = repository.template(enrollment.versionId());
        if (!PENDING.equals(template.state()) || !enrollmentId.equals(profile.pendingEnrollmentId())) throw new BiometricException(CHALLENGE_CONSUMED);
        Template previous = null;
        if (renewal) {
            requireFreshMfa(actor);
            previous = requireActiveVersion(actor, profile, consent, enrollment.previousVersionId());
        }
        String failure = captures.verify(actor, template, previous, challenge, frames);
        requireActor(actor);
        if (!consent.validAt(Instant.now(clock))) {
            repository.clear(profile, "REVOKED", "CANCELLED");
            throw new BiometricException(NO_CONSENT);
        }
        if (!Instant.now(clock).isBefore(enrollment.expiresAt())) {
            repository.discardPending(profile, "EXPIRED");
            throw new BiometricException(CHALLENGE_EXPIRED);
        }
        if (renewal) {
            requireFreshMfa(actor);
            requireActiveVersion(actor, profile, consent, enrollment.previousVersionId());
        }
        if (failure != null) {
            int failures = enrollment.failures() + 1;
            repository.reject(enrollment, failures, failures >= 5);
            repository.audit(actor.subjectId(), "CAPTURE_REJECTED", enrollmentId, Instant.now(clock));
            return new EnrollmentView(enrollmentId, failures >= 5 ? "FAILED" : PENDING,
                    enrollment.expiresAt(), Math.max(0, 5 - failures), null, failure, actor.source());
        }
        repository.activate(profile, enrollment, consent.expiresAt());
        repository.audit(actor.subjectId(), renewal ? "PROFILE_RENEWED" : "PROFILE_ACTIVATED", enrollmentId, Instant.now(clock));
        events.append(profile.id(), renewal ? BiometricLifecycleEvents.Type.RENEWED : BiometricLifecycleEvents.Type.ACTIVATED, Instant.now(clock));
        if (renewal) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { metrics.counter("unibio.biometric.renewal.committed").increment(); }
            });
        }
        return new EnrollmentView(enrollmentId, "ACTIVE", enrollment.expiresAt(), 0, null, null, actor.source());
    }

    public EnrollmentView enrollment(Actor actor, UUID id) {
        requireActor(actor);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        return view(enrollment(profile, id, false), false, null, actor.source());
    }

    public EnrollmentView renewal(Actor actor, UUID id) {
        requireActor(actor);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        var enrollment = enrollment(profile, id, true);
        if (!enrollment.sessionBinding().equals(actor.sessionBinding())) throw new BiometricException(NOT_FOUND);
        return view(enrollment, false, null, actor.source());
    }

    private Enrollment enrollment(Profile profile, UUID id, boolean renewal) {
        return repository.findEnrollment(profile.id(), id).filter(value -> value.renewal() == renewal)
                .orElseThrow(() -> new BiometricException(NOT_FOUND));
    }

    public ProfileView status(Actor actor) {
        requireActor(actor);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        var consent = repository.latestConsent(actor.subjectId()).orElse(null);
        if (consent != null && (!consent.validAt(Instant.now(clock)) || !currentPolicy(consent))
                && ("ACTIVE".equals(profile.state()) || PENDING.equals(profile.state()))) {
            repository.clear(profile, "REVOKED", "CANCELLED");
            profile = new Profile(profile.id(), actor.subjectId(), "REVOKED", null, null, null);
        }
        return new ProfileView(profile.id(), profile.state(), profile.activeVersionId(), consent == null ? null : consent.id(),
                consent == null ? "NONE" : currentPolicy(consent) ? consent.stateAt(Instant.now(clock)) : "OUTDATED", actor.source());
    }

    public void revoke(Actor actor, UUID id) {
        requireActor(actor);
        var profile = repository.lockProfile(actor.subjectId());
        Instant now = Instant.now(clock);
        if (!repository.revokeConsent(actor.subjectId(), id, now)) throw new BiometricException(NOT_FOUND);
        var receipt = ledger.append(profile.id(), actor.subjectId(), id, BiometricRevocationLedger.Kind.REVOKE, now);
        if (repository.latestConsent(actor.subjectId()).filter(value -> value.id().equals(id)).isPresent()
                && !"REVOKED".equals(profile.state())) {
            jobs.block(profile.id());
            repository.clear(profile, "REVOKED", "CANCELLED");
            events.append(profile.id(), BiometricLifecycleEvents.Type.REVOKED, Instant.now(clock));
        }
        repository.audit(actor.subjectId(), "CONSENT_REVOKED", id, now);
        receipt.ifPresent(repository::markRevocationApplied);
    }

    public void delete(Actor actor) {
        requireActor(actor);
        var profile = repository.lockProfile(actor.subjectId());
        var receipt = ledger.append(profile.id(), actor.subjectId(), null, BiometricRevocationLedger.Kind.DELETE, Instant.now(clock));
        jobs.block(profile.id());
        repository.clear(profile, "NOT_REGISTERED", "CANCELLED");
        if (!"NOT_REGISTERED".equals(profile.state())) {
            events.append(profile.id(), BiometricLifecycleEvents.Type.DELETED, Instant.now(clock));
        }
        repository.audit(actor.subjectId(), "PROFILE_DELETED", profile.id(), Instant.now(clock));
        receipt.ifPresent(repository::markRevocationApplied);
    }

    public int purgeExpired() { return repository.expirePending(Instant.now(clock)); }

    private Profile expire(Profile profile) {
        if (profile.pendingExpiresAt() != null && !Instant.now(clock).isBefore(profile.pendingExpiresAt())) {
            repository.discardPending(profile, "EXPIRED");
            boolean renewal = profile.activeVersionId() != null;
            repository.audit(profile.subjectId(), renewal ? "RENEWAL_EXPIRED" : "ENROLLMENT_EXPIRED",
                    profile.pendingEnrollmentId(), Instant.now(clock));
            return new Profile(profile.id(), profile.subjectId(), renewal ? "ACTIVE" : "NOT_REGISTERED",
                    profile.activeVersionId(), null, null);
        }
        return profile;
    }
    private Template requireActiveVersion(Actor actor, Profile profile, Consent consent, UUID expectedVersionId) {
        if (!"ACTIVE".equals(profile.state()) || profile.activeVersionId() == null) throw new BiometricException(PROFILE_REQUIRED);
        if (!expectedVersionId.equals(profile.activeVersionId())) throw new BiometricException(PROFILE_VERSION_CONFLICT);
        var previous = repository.template(expectedVersionId);
        if (!"ACTIVE".equals(previous.state()) || !previous.consentId().equals(consent.id())
                || !Instant.now(clock).isBefore(previous.expiresAt())) throw new BiometricException(PROFILE_VERSION_CONFLICT);
        boolean local = pulseLocalTest && "PULSE".equals(actor.source()) && "LOCAL_TEST".equals(previous.source());
        if (!local && !("MOCK".equals(actor.source()) && "MOCK".equals(previous.source()))) {
            throw new BiometricException(SOURCE_MISMATCH);
        }
        return previous;
    }

    private void requireFreshMfa(Actor actor) {
        Instant now = Instant.now(clock);
        Instant verified = actor.mfaVerifiedAt();
        if (verified == null || verified.isAfter(now) || !now.isBefore(verified.plusSeconds(MFA_MAX_AGE_SECONDS))) {
            throw new BiometricException(STEP_UP_REQUIRED);
        }
    }

    private static Instant earliest(Instant first, Instant... rest) {
        for (Instant value : rest) if (value.isBefore(first)) first = value;
        return first;
    }

    private String challenge(UUID id, String binding, boolean renewal) {
        return tokens.issue(id, renewal ? "renewal:" + binding : binding);
    }

    private Consent consent(Actor actor) {
        var consent = repository.latestConsent(actor.subjectId()).orElseThrow(() -> new BiometricException(NO_CONSENT));
        requireConsent(consent, Instant.now(clock));
        return consent;
    }
    private void requireConsent(Consent consent, Instant now) {
        if (!consent.validAt(now) || !currentPolicy(consent)) throw new BiometricException(NO_CONSENT);
    }
    private boolean currentPolicy(Consent consent) {
        return document.version().equals(consent.policyVersion()) && document.hash().equals(consent.documentHash());
    }
    private void requireActor(Actor actor) {
        if (!Instant.now(clock).isBefore(actor.authorizationExpiresAt())) throw new BiometricException(AUTH_REQUIRED);
        if (!"MOCK".equals(actor.source()) && !("PULSE".equals(actor.source())
                && "urn:unibio:provider:pulse".equals(actor.universityIssuer()))) throw new BiometricException(IDENTITY_SOURCE_UNSUPPORTED);
    }
    private EnrollmentView view(Enrollment enrollment, boolean includeChallenge, String code, String source) {
        return new EnrollmentView(enrollment.id(), enrollment.state(), enrollment.expiresAt(), PENDING.equals(enrollment.state()) ? Math.max(0, 5 - enrollment.failures()) : 0,
                includeChallenge ? challenge(enrollment.id(), enrollment.sessionBinding(), enrollment.renewal()) : null, code, source);
    }
}
