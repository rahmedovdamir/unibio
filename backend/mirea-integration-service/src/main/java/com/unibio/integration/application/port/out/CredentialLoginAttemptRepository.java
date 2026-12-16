package com.unibio.integration.application.port.out;

import com.unibio.integration.domain.model.CredentialLoginAttempt;
import java.time.Instant;
import java.util.Optional;

public interface CredentialLoginAttemptRepository {
    Optional<CredentialLoginAttempt> findForUpdate(String referenceHash);
    void lockAccount(String accountHash);
    long countRecent(String accountHash, Instant since);
    void insert(CredentialLoginAttempt attempt);
    void finish(String referenceHash, int failures, boolean consumed);
}
