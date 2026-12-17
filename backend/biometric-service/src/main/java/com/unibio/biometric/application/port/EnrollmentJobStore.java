package com.unibio.biometric.application.port;

import com.unibio.biometric.domain.Template;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface EnrollmentJobStore {
    record Job(UUID id, UUID profileId, UUID consentId, String modelVersion, UUID claimId, int attempts) {}
    record Summary(UUID id, int requested, Map<String, Integer> states) {}
    Summary enqueue(UUID owner, String key, String digest, List<UUID> subjects, String model, String policy,
                    String documentHash, Instant now);
    Optional<Summary> status(UUID owner, UUID id);
    List<Job> claim(int limit, Instant now);
    UUID eligibleSubject(Job job, String policy, String documentHash, Instant now);
    boolean stage(Job job, Template template, String policy, String documentHash);
    void fail(Job job, String state, Instant now);
    boolean redrive(UUID owner, UUID batchId, UUID jobId, String policy, String documentHash);
    record Staged(UUID jobId, Template template) {}
    Optional<Staged> candidate(UUID profileId, UUID consentId, Instant now);
    void adopted(UUID jobId);
    int purge(Instant now);
    void block(UUID profileId);
    void allow(UUID profileId);
}
