package com.unibio.biometric.application;

import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.BiometricRepository;
import com.unibio.biometric.application.port.ChallengeTokens;
import com.unibio.biometric.application.port.EnrollmentPhotoPort;
import com.unibio.biometric.application.port.TemplateCipher;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.biometric.domain.Consent;
import com.unibio.biometric.domain.Enrollment;
import com.unibio.biometric.domain.Profile;
import com.unibio.biometric.domain.Template;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static com.unibio.biometric.domain.BiometricException.Code.*;

@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = BiometricException.class)
public class BiometricLifecycleService {
    private static final String PENDING = "PENDING_CONFIRMATION";
    private final BiometricRepository repository;
    private final EnrollmentPhotoPort photos;
    private final BiometricEnginePort engine;
    private final TemplateCipher cipher;
    private final ChallengeTokens tokens;
    private final ConsentDocument document;
    private final Clock clock;

    public record EnrollmentView(UUID id, String state, Instant expiresAt, int remainingAttempts,
                                 String challenge, String code, String source) {}
    public record ProfileView(UUID profileId, String state, UUID activeVersionId, UUID consentId, String consentState, String source) {}

    public Consent grant(Actor actor, boolean accepted, String version, String hash) {
        requireActor(actor);
        document.verify(accepted, version, hash);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        var existing = repository.latestConsent(actor.subjectId()).orElse(null);
        Instant now = Instant.now(clock);
        if (existing != null && existing.validAt(now) && currentPolicy(existing)) return existing;
        if ("ACTIVE".equals(profile.state()) || PENDING.equals(profile.state())) {
            repository.clear(profile, "REVOKED", "CANCELLED");
        }
        var consent = new Consent(UUID.randomUUID(), actor.subjectId(), version, hash,
                "mock-receipt:" + UUID.randomUUID(), now, now.plusSeconds(365L * 24 * 60 * 60), null);
        repository.insertConsent(consent);
        repository.audit(actor.subjectId(), "CONSENT_GRANTED", consent.id(), now);
        return consent;
    }

    public EnrollmentView start(Actor actor, String idempotencyKey) {
        requireActor(actor);
        if (idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9_-]{1,128}")) throw new BiometricException(INVALID_CAPTURE);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        var consent = consent(actor);
        var existing = repository.findByKey(profile.id(), idempotencyKey).orElse(null);
        if (existing != null) {
            if (!existing.sessionBinding().equals(actor.sessionBinding())) throw new BiometricException(IDEMPOTENCY_CONFLICT);
            return view(existing, PENDING.equals(existing.state()), null);
        }
        if ("ACTIVE".equals(profile.state())) throw new BiometricException(ALREADY_ACTIVE);
        if (PENDING.equals(profile.state())) throw new BiometricException(ENROLLMENT_IN_PROGRESS);
        if (repository.recentEnrollmentRequests(profile.id(), Instant.now(clock).minusSeconds(60)) >= 3) throw new BiometricException(RATE_LIMITED);
        repository.audit(actor.subjectId(), "ENROLLMENT_REQUESTED", profile.id(), Instant.now(clock));
        var photo = photos.get(actor);
        var model = engine.modelInfo();
        if (!"MOCK".equals(photo.source()) || !photo.source().equals(model.source())) throw new BiometricException(SOURCE_MISMATCH);
        if (photo.image().length == 0 || photo.image().length > 1024 * 1024) throw new BiometricException(PHOTO_UNAVAILABLE);
        var extracted = engine.extract(photo.image(), model.modelVersion());
        requireTemplate(extracted, model.modelVersion(), model.source(), model.dimension());
        Instant now = Instant.now(clock);
        requireActor(actor);
        requireConsent(consent, now);
        UUID id = UUID.randomUUID(), versionId = UUID.randomUUID();
        Instant expires = now.plusSeconds(60);
        String challenge = tokens.issue(id, actor.sessionBinding());
        var enrollment = new Enrollment(id, profile.id(), consent.id(), actor.sessionBinding(), idempotencyKey,
                tokens.hash(challenge), versionId, PENDING, expires, 0);
        var protectedTemplate = cipher.encrypt(actor.subjectId(), versionId, consent.id(), model.modelVersion(),
                model.source(), extracted.embedding());
        var template = new Template(versionId, profile.id(), consent.id(), model.modelVersion(), model.padModelVersion(),
                model.dimension(), model.source(), protectedTemplate, PENDING, expires);
        repository.start(profile, enrollment, template, now);
        repository.audit(actor.subjectId(), "ENROLLMENT_STARTED", id, now);
        return view(enrollment, true, null);
    }

    public EnrollmentView capture(Actor actor, UUID enrollmentId, String challenge, List<byte[]> frames) {
        requireActor(actor);
        if (challenge == null || !challenge.matches("[A-Za-z0-9_-]{43}")) throw new BiometricException(CHALLENGE_INVALID);
        if (frames == null || frames.isEmpty() || frames.size() > 5
                || frames.stream().anyMatch(frame -> frame == null || frame.length == 0 || frame.length > 1024 * 1024)
                || frames.stream().mapToLong(frame -> frame.length).sum() > 5L * 1024 * 1024) throw new BiometricException(INVALID_CAPTURE);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        var enrollment = repository.findEnrollment(profile.id(), enrollmentId).orElseThrow(() -> new BiometricException(NOT_FOUND));
        enrollment.requirePending(actor, tokens.hash(challenge), Instant.now(clock));
        var consent = consent(actor);
        if (!consent.id().equals(enrollment.consentId())) throw new BiometricException(NO_CONSENT);
        var template = repository.template(enrollment.versionId());
        if (!PENDING.equals(template.state()) || !enrollmentId.equals(profile.pendingEnrollmentId())) throw new BiometricException(CHALLENGE_CONSUMED);
        var presentation = engine.evaluate(frames, challenge, template.padModelVersion());
        if (!template.source().equals(presentation.source()) || !template.padModelVersion().equals(presentation.padModelVersion())) throw new BiometricException(MODEL_MISMATCH);
        String failure = "PASS".equals(presentation.decision()) ? null : "PRESENTATION_" + presentation.decision();
        if (failure == null) {
            var probe = engine.extract(frames.getFirst(), template.modelVersion());
            if (!probe.qualityPassed()) failure = "QUALITY_REJECTED";
            else {
                requireTemplate(probe, template.modelVersion(), template.source(), template.dimension());
                float[] reference = cipher.decrypt(actor.subjectId(), template);
                try {
                    var comparison = engine.compare(reference, probe.embedding(), template.modelVersion(), template.source());
                    if (!template.source().equals(comparison.source()) || !template.modelVersion().equals(comparison.modelVersion())
                            || !Float.isFinite(comparison.similarity()) || comparison.similarity() < -1f || comparison.similarity() > 1f) throw new BiometricException(MODEL_MISMATCH);
                    // Этот порог применим только к детерминированным synthetic fixtures.
                    if (comparison.similarity() < 0.99999f) failure = "FACE_MISMATCH";
                } finally { Arrays.fill(reference, 0); }
            }
        }
        requireActor(actor);
        if (!consent.validAt(Instant.now(clock))) {
            repository.clear(profile, "REVOKED", "CANCELLED");
            throw new BiometricException(NO_CONSENT);
        }
        if (!Instant.now(clock).isBefore(enrollment.expiresAt())) {
            repository.clear(profile, "EXPIRED", "EXPIRED");
            throw new BiometricException(CHALLENGE_EXPIRED);
        }
        if (failure != null) {
            int failures = enrollment.failures() + 1;
            repository.reject(enrollment, failures, failures >= 5);
            repository.audit(actor.subjectId(), "CAPTURE_REJECTED", enrollmentId, Instant.now(clock));
            return new EnrollmentView(enrollmentId, failures >= 5 ? "FAILED" : PENDING,
                    enrollment.expiresAt(), Math.max(0, 5 - failures), null, failure, "MOCK");
        }
        repository.activate(profile, enrollment, consent.expiresAt());
        repository.audit(actor.subjectId(), "PROFILE_ACTIVATED", enrollmentId, Instant.now(clock));
        return new EnrollmentView(enrollmentId, "ACTIVE", enrollment.expiresAt(), 0, null, null, "MOCK");
    }

    public EnrollmentView enrollment(Actor actor, UUID id) {
        requireActor(actor);
        var profile = expire(repository.lockProfile(actor.subjectId()));
        return view(repository.findEnrollment(profile.id(), id).orElseThrow(() -> new BiometricException(NOT_FOUND)), false, null);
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
                consent == null ? "NONE" : currentPolicy(consent) ? consent.stateAt(Instant.now(clock)) : "OUTDATED", "MOCK");
    }

    public void revoke(Actor actor, UUID id) {
        requireActor(actor);
        var profile = repository.lockProfile(actor.subjectId());
        if (!repository.revokeConsent(actor.subjectId(), id, Instant.now(clock))) throw new BiometricException(NOT_FOUND);
        if (repository.latestConsent(actor.subjectId()).filter(value -> value.id().equals(id)).isPresent()) {
            repository.clear(profile, "REVOKED", "CANCELLED");
        }
        repository.audit(actor.subjectId(), "CONSENT_REVOKED", id, Instant.now(clock));
    }

    public void delete(Actor actor) {
        requireActor(actor);
        var profile = repository.lockProfile(actor.subjectId());
        repository.clear(profile, "NOT_REGISTERED", "CANCELLED");
        repository.audit(actor.subjectId(), "PROFILE_DELETED", profile.id(), Instant.now(clock));
    }

    public int purgeExpired() { return repository.expirePending(Instant.now(clock)); }

    private Profile expire(Profile profile) {
        if (profile.pendingExpiresAt() != null && !Instant.now(clock).isBefore(profile.pendingExpiresAt())) {
            repository.clear(profile, "EXPIRED", "EXPIRED");
            repository.audit(profile.subjectId(), "ENROLLMENT_EXPIRED", profile.pendingEnrollmentId(), Instant.now(clock));
            return new Profile(profile.id(), profile.subjectId(), "NOT_REGISTERED", null, null, null);
        }
        return profile;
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
        return ConsentDocument.VERSION.equals(consent.policyVersion()) && document.hash().equals(consent.documentHash());
    }
    private void requireActor(Actor actor) {
        if (!Instant.now(clock).isBefore(actor.authorizationExpiresAt())) throw new BiometricException(AUTH_REQUIRED);
        if (!"MOCK".equals(actor.source())) throw new BiometricException(IDENTITY_SOURCE_UNSUPPORTED);
    }
    private static void requireTemplate(BiometricEnginePort.Extracted template, String version, String source, int dimension) {
        if (!template.qualityPassed()) throw new BiometricException(QUALITY_REJECTED);
        if (!version.equals(template.modelVersion()) || !source.equals(template.source())
                || template.embedding().length != dimension || dimension < 1 || dimension > 4096) throw new BiometricException(MODEL_MISMATCH);
        double norm = 0;
        for (float value : template.embedding()) {
            if (!Float.isFinite(value)) throw new BiometricException(MODEL_MISMATCH);
            norm += (double) value * value;
        }
        if (norm == 0) throw new BiometricException(MODEL_MISMATCH);
    }
    private EnrollmentView view(Enrollment enrollment, boolean includeChallenge, String code) {
        return new EnrollmentView(enrollment.id(), enrollment.state(), enrollment.expiresAt(), PENDING.equals(enrollment.state()) ? Math.max(0, 5 - enrollment.failures()) : 0,
                includeChallenge ? tokens.issue(enrollment.id(), enrollment.sessionBinding()) : null, code, "MOCK");
    }
}
