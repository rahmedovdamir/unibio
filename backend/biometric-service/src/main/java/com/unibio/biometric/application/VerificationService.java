package com.unibio.biometric.application;

import com.unibio.biometric.application.port.BiometricRepository;
import com.unibio.biometric.application.port.ChallengeTokens;
import com.unibio.biometric.application.port.DispatchAssertions;
import com.unibio.biometric.application.port.VerificationRepository;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.biometric.domain.Profile;
import com.unibio.biometric.domain.Template;
import com.unibio.biometric.domain.Verification;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.unibio.biometric.domain.BiometricException.Code.*;

@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = BiometricException.class)
public class VerificationService {
    private final BiometricRepository biometrics;
    private final VerificationRepository verifications;
    private final CaptureVerifier captures;
    private final ChallengeTokens tokens;
    private final DispatchAssertions assertions;
    private final ConsentDocument document;
    private final Clock clock;

    public record View(UUID id, String state, Instant expiresAt, int remainingAttempts, String challenge,
                       String grantRef, Instant grantExpiresAt, String code, String source) {
        @Override public String toString() { return "VerificationView[id=" + id + ", state=" + state + "]"; }
    }
    public record Dispatch(String assertion, Instant expiresAt) {
        @Override public String toString() { return "Dispatch[REDACTED]"; }
    }

    // Только внутренний Attendance caller создаёт привязку к операции; браузер передаёт лишь capture.
    public View create(Actor actor, UUID operationId, String operationDigest, Instant deadline) {
        requireActor(actor);
        if (operationId == null || operationDigest == null || !operationDigest.matches("[A-Za-z0-9_-]{43}")
                || deadline == null || !Instant.now(clock).isBefore(deadline)) throw new BiometricException(INVALID_OPERATION);
        var profile = biometrics.lockProfile(actor.subjectId());
        var template = active(actor, profile, null);
        var existing = verifications.findOperation(profile.id(), operationId).orElse(null);
        if (existing != null) {
            if (!same(existing.operationDigest(), operationDigest) || !existing.sessionBinding().equals(actor.sessionBinding())) throw new BiometricException(IDEMPOTENCY_CONFLICT);
            existing = expire(existing);
            return view(existing, "WAITING_CAPTURE".equals(existing.state()), null);
        }
        Instant now = Instant.now(clock);
        if (!now.isBefore(deadline)) throw new BiometricException(CHALLENGE_EXPIRED);
        if (verifications.recentRequests(profile.id(), now.minusSeconds(60)) >= 5) throw new BiometricException(RATE_LIMITED);
        UUID id = UUID.randomUUID();
        Instant expiry = earliest(deadline, now.plusSeconds(60), template.expiresAt());
        var verification = new Verification(id, profile.id(), template.consentId(), template.id(), operationId,
                operationDigest, actor.sessionBinding(), tokens.hash(challenge(id, actor.sessionBinding())), null,
                "WAITING_CAPTURE", expiry, null, 0);
        verifications.insert(verification, now);
        biometrics.audit(actor.subjectId(), "VERIFICATION_CREATED", id, now);
        return view(verification, true, null);
    }

    public View capture(Actor actor, UUID id, String challenge, List<byte[]> frames) {
        requireActor(actor);
        CaptureVerifier.requireFrames(frames);
        if ("PULSE".equals(actor.source()) && frames.size() != 3) throw new BiometricException(INVALID_CAPTURE);
        var profile = biometrics.lockProfile(actor.subjectId());
        var verification = load(actor, profile, id);
        requireState(verification, "WAITING_CAPTURE");
        if (challenge == null || !challenge.matches("[A-Za-z0-9_-]{43}")
                || !same(verification.challengeHash(), tokens.hash(challenge))) throw new BiometricException(CHALLENGE_INVALID);
        var template = active(actor, profile, verification);
        String failure = captures.verify(actor, template, challenge, frames);
        requireActor(actor);
        active(actor, profile, verification);
        if (!Instant.now(clock).isBefore(verification.expiresAt())) {
            verifications.state(id, "EXPIRED");
            throw new BiometricException(CHALLENGE_EXPIRED);
        }
        Instant now = Instant.now(clock);
        if (failure != null) {
            verifications.rejected(id, verification.failures() + 1);
            biometrics.audit(actor.subjectId(), "VERIFICATION_REJECTED", id, now);
        } else {
            Instant expiry = earliest(verification.expiresAt(), now.plusSeconds(30), template.expiresAt());
            verifications.verified(id, tokens.hash(grant(verification)), expiry);
            biometrics.audit(actor.subjectId(), "VERIFICATION_PASSED", id, now);
        }
        return view(verifications.find(profile.id(), id).orElseThrow(), false, failure);
    }

    public View status(Actor actor, UUID id) {
        requireActor(actor);
        var profile = biometrics.lockProfile(actor.subjectId());
        var verification = load(actor, profile, id);
        if ("VERIFIED".equals(verification.state())) active(actor, profile, verification);
        return view(verification, false, null);
    }

    public Dispatch consume(Actor actor, UUID id, String grantRef, UUID operationId, String operationDigest) {
        requireActor(actor);
        var profile = biometrics.lockProfile(actor.subjectId());
        var verification = load(actor, profile, id);
        requireState(verification, "VERIFIED");
        if (!verification.operationId().equals(operationId) || !same(verification.operationDigest(), operationDigest)) throw new BiometricException(IDEMPOTENCY_CONFLICT);
        if (grantRef == null || !grantRef.matches("[A-Za-z0-9_-]{43}")
                || !same(verification.grantHash(), tokens.hash(grantRef))) throw new BiometricException(CHALLENGE_INVALID);
        active(actor, profile, verification);
        Instant expiry = earliest(verification.grantExpiresAt(), Instant.now(clock).plusSeconds(15), actor.authorizationExpiresAt());
        if (!Instant.now(clock).isBefore(expiry)) {
            verifications.state(id, "EXPIRED");
            throw new BiometricException(CHALLENGE_EXPIRED);
        }
        String assertion = assertions.issue(actor, verification, expiry);
        verifications.prepareDispatch(id, expiry);
        biometrics.audit(actor.subjectId(), "GRANT_CONSUMED", id, Instant.now(clock));
        return new Dispatch(assertion, expiry);
    }

    public record DispatchIntent(UUID verificationId, UUID subjectId, UUID operationId,
                                 String digest, String sessionBinding, UUID versionId, UUID consentId, String environment) {
        @Override public String toString() { return "DispatchIntent[REDACTED]"; }
    }

    // Commit перед выходом из RPC. Revoke/delete/renewal используют ту же блокировку профиля.
    @Transactional(propagation = Propagation.REQUIRED)
    public void authorizeDispatch(DispatchIntent intent) {
        if (!document.source().toLowerCase(java.util.Locale.ROOT).equals(intent.environment()) || intent.sessionBinding() == null
                || !intent.sessionBinding().matches("[a-f0-9]{64}")) throw new BiometricException(INVALID_OPERATION);
        var profile = biometrics.lockProfile(intent.subjectId());
        var v = verifications.find(profile.id(), intent.verificationId())
                .orElseThrow(() -> new BiometricException(NOT_FOUND));
        if (!v.operationId().equals(intent.operationId()) || !same(v.operationDigest(), intent.digest())
                || !same(v.sessionBinding(), intent.sessionBinding()) || !v.versionId().equals(intent.versionId())
                || !v.consentId().equals(intent.consentId())) throw new BiometricException(IDEMPOTENCY_CONFLICT);
        requireState(v, "DISPATCH_PENDING");
        activeProfile(intent.subjectId(), profile, v);
        Instant now = clock.instant();
        if (!verifications.authorizeDispatch(v.id(), now)) throw new BiometricException(CHALLENGE_EXPIRED);
        biometrics.audit(intent.subjectId(), "DISPATCH_AUTHORIZED", v.id(), now);
    }

    public int purgeExpired() { return verifications.expire(Instant.now(clock)); }

    private Template active(Actor actor, Profile profile, Verification verification) {
        requireActor(actor);
        return activeProfile(actor.subjectId(), profile, verification);
    }
    private Template activeProfile(UUID subjectId, Profile profile, Verification verification) {
        var consent = biometrics.latestConsent(subjectId).orElseThrow(() -> new BiometricException(NO_CONSENT));
        Instant now = Instant.now(clock);
        if (!consent.validAt(now) || !document.version().equals(consent.policyVersion())
                || !document.hash().equals(consent.documentHash())) throw new BiometricException(NO_CONSENT);
        if (!"ACTIVE".equals(profile.state()) || profile.activeVersionId() == null) throw new BiometricException(PROFILE_REQUIRED);
        if (verification != null && (!verification.versionId().equals(profile.activeVersionId())
                || !verification.consentId().equals(consent.id()))) throw new BiometricException(PROFILE_VERSION_CONFLICT);
        var template = biometrics.template(profile.activeVersionId());
        if (!"ACTIVE".equals(template.state()) || !now.isBefore(template.expiresAt())
                || !template.consentId().equals(consent.id())) throw new BiometricException(PROFILE_VERSION_CONFLICT);
        if ("PULSE".equals(document.source())) {
            if (!"LOCAL_TEST".equals(template.source()) || template.dimension() != 128
                    || !template.padModelVersion().startsWith("minifasnet-v2-")) throw new BiometricException(SOURCE_MISMATCH);
        } else if (!"MOCK".equals(template.source())) throw new BiometricException(SOURCE_MISMATCH);
        return template;
    }
    private Verification load(Actor actor, Profile profile, UUID id) {
        requireActor(actor);
        var verification = verifications.find(profile.id(), id).orElseThrow(() -> new BiometricException(NOT_FOUND));
        if (!verification.sessionBinding().equals(actor.sessionBinding())) throw new BiometricException(CHALLENGE_INVALID);
        return expire(verification);
    }
    private Verification expire(Verification v) {
        if (("WAITING_CAPTURE".equals(v.state()) && !Instant.now(clock).isBefore(v.expiresAt()))
                || (("VERIFIED".equals(v.state()) || "DISPATCH_PENDING".equals(v.state()))
                && !Instant.now(clock).isBefore(v.grantExpiresAt()))) {
            verifications.state(v.id(), "EXPIRED");
            return new Verification(v.id(), v.profileId(), v.consentId(), v.versionId(), v.operationId(), v.operationDigest(),
                    v.sessionBinding(), null, null, "EXPIRED", v.expiresAt(), v.grantExpiresAt(), v.failures());
        }
        return v;
    }
    private void requireState(Verification verification, String expected) {
        if ("EXPIRED".equals(verification.state())) throw new BiometricException(CHALLENGE_EXPIRED);
        if (!expected.equals(verification.state())) throw new BiometricException(CHALLENGE_CONSUMED);
    }
    private void requireActor(Actor actor) {
        if (!Instant.now(clock).isBefore(actor.authorizationExpiresAt())) throw new BiometricException(AUTH_REQUIRED);
        if (!document.source().equals(actor.source()) || ("PULSE".equals(actor.source())
                && !"urn:unibio:provider:pulse".equals(actor.universityIssuer()))) throw new BiometricException(IDENTITY_SOURCE_UNSUPPORTED);
    }
    private View view(Verification v, boolean includeChallenge, String code) {
        boolean verified = "VERIFIED".equals(v.state());
        return new View(v.id(), v.state(), v.expiresAt(), "WAITING_CAPTURE".equals(v.state()) ? 5 - v.failures() : 0,
                includeChallenge ? challenge(v.id(), v.sessionBinding()) : null, verified ? grant(v) : null,
                v.grantExpiresAt(), code, document.source());
    }
    private String challenge(UUID id, String binding) { return tokens.issue(id, "verification:" + binding); }
    private String grant(Verification v) { return tokens.issue(v.id(), "grant:" + v.sessionBinding()); }
    private static boolean same(String expected, String actual) {
        return actual != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), actual.getBytes(StandardCharsets.US_ASCII));
    }
    private static Instant earliest(Instant first, Instant... rest) {
        for (Instant value : rest) if (value.isBefore(first)) first = value;
        return first;
    }
}
