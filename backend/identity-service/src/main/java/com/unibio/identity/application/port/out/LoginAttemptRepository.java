package com.unibio.identity.application.port.out;

import com.unibio.identity.domain.model.LoginAttempt;

import java.util.Optional;

public interface LoginAttemptRepository {

    Optional<LoginAttempt> findByStateHashForUpdate(String stateHash);

    LoginAttempt save(LoginAttempt attempt);
}
