package com.unibio.identity.application.port.out;

import com.unibio.identity.application.port.out.UniversityIdentityPort.Bind;
import com.unibio.identity.domain.model.ExternalAccountLink;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface LoginBindingRepository {
    long reserve(String issuer, String subject);
    void save(Pending pending);
    Optional<Pending> find(String attemptHash, String browserHash);
    void claimResume(String attemptHash);
    void activate(Bind command);
    void finish(Bind command, String tokenHash, UUID receiptId);
    boolean current(String tokenHash, ExternalAccountLink link);

    record Pending(Bind command, Instant bindUntil, Instant mfaVerifiedAt) {}
}
