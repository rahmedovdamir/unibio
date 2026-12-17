package com.unibio.biometric.application.port;

import com.unibio.biometric.domain.Consent;
import com.unibio.biometric.domain.Enrollment;
import com.unibio.biometric.domain.Profile;
import com.unibio.biometric.domain.Template;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface BiometricRepository {
    Profile lockProfile(UUID subjectId);
    Profile lockExistingProfile(UUID profileId);
    void replayRevocations(UUID profileId);
    void markRevocationApplied(BiometricRevocationLedger.Entry entry);
    Optional<Consent> latestConsent(UUID subjectId);
    void insertConsent(Consent consent);
    boolean revokeConsent(UUID subjectId, UUID consentId, Instant now);
    Optional<Enrollment> findByKey(UUID profileId, String key);
    Optional<Enrollment> findEnrollment(UUID profileId, UUID id);
    long recentEnrollmentRequests(UUID profileId, Instant since);
    Template template(UUID versionId);
    void start(Profile profile, Enrollment enrollment, Template template, Instant now);
    void adopt(Profile profile, Enrollment enrollment, Instant now);
    void reject(Enrollment enrollment, int failures, boolean terminal);
    void activate(Profile profile, Enrollment enrollment, Instant expiresAt);
    void discardPending(Profile profile, String state);
    void clear(Profile profile, String state, String enrollmentState);
    int expirePending(Instant now);
    void audit(UUID subjectId, String event, UUID resourceId, Instant now);
}
