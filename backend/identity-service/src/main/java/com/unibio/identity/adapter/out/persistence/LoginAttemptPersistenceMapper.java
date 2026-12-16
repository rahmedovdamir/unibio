package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.domain.model.LoginAttempt;

final class LoginAttemptPersistenceMapper {

    private LoginAttemptPersistenceMapper() {
    }

    static LoginAttempt toDomain(LoginAttemptJpaEntity entity) {
        return new LoginAttempt(
                entity.getStateHash(),
                entity.getBrowserBindingHash(),
                entity.getRedirectUri(),
                entity.getExpiresAt(),
                entity.getConsumedAt());
    }

    static LoginAttemptJpaEntity toEntity(LoginAttempt attempt) {
        LoginAttemptJpaEntity entity = new LoginAttemptJpaEntity();
        entity.setStateHash(attempt.stateHash());
        entity.setBrowserBindingHash(attempt.browserBindingHash());
        entity.setRedirectUri(attempt.redirectUri());
        entity.setExpiresAt(attempt.expiresAt());
        entity.setConsumedAt(attempt.consumedAt());
        return entity;
    }
}
