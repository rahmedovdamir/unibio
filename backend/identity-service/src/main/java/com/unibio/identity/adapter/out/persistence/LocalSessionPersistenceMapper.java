package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.domain.model.LocalSession;

final class LocalSessionPersistenceMapper {

    private LocalSessionPersistenceMapper() {
    }

    static LocalSession toDomain(LocalSessionJpaEntity entity) {
        return new LocalSession(
                entity.getTokenHash(), entity.getUserId(), entity.getExpiresAt(), entity.getRevokedAt(), entity.getMfaVerifiedAt());
    }

    static LocalSessionJpaEntity toEntity(LocalSession session) {
        LocalSessionJpaEntity entity = new LocalSessionJpaEntity();
        entity.setTokenHash(session.tokenHash());
        entity.setUserId(session.userId());
        entity.setExpiresAt(session.expiresAt());
        entity.setRevokedAt(session.revokedAt());
        entity.setMfaVerifiedAt(session.mfaVerifiedAt());
        return entity;
    }
}
