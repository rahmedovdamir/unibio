package com.unibio.attendance.application.port;

import com.unibio.attendance.domain.Attempt;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AttemptRepository {
    void lockSubject(UUID subjectId);
    Optional<Attempt> find(UUID subjectId, UUID id);
    Optional<Attempt> findKey(UUID subjectId, String keyHash);
    boolean unresolved(UUID subjectId, UUID exceptId);
    long recent(UUID subjectId, Instant since);
    void insert(Attempt attempt, Instant now);
    void challenge(UUID id, UUID verificationId, Instant expiresAt);
    boolean transition(UUID id, String expected, String state, String code, Instant now);
    void finish(UUID id, UniversityAttendancePort.Result result, Instant now);
    int recover(Instant now);
}
