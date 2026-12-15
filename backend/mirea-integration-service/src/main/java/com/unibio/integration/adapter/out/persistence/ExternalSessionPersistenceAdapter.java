package com.unibio.integration.adapter.out.persistence;

import com.unibio.integration.application.port.out.ExternalSessionRepository;
import com.unibio.integration.application.port.out.SessionCipher;
import com.unibio.integration.domain.model.ExternalSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class ExternalSessionPersistenceAdapter implements ExternalSessionRepository {

    private final ExternalSessionSpringDataRepository repository;
    private final SessionCipher cipher;

    @Override
    public Optional<ExternalSession> findByUserId(UUID userId) {
        return repository.findById(userId).map(this::toDomain);
    }

    @Override
    public ExternalSession save(ExternalSession session) {
        ExternalSessionJpaEntity entity = repository.findById(session.userId())
                .orElseGet(ExternalSessionJpaEntity::new);
        entity.setUserId(session.userId());
        entity.setEncryptedTokenBundle(cipher.encrypt(session.userId(), session.credentials()));
        entity.setKeyRef(cipher.keyRef());
        entity.setExpiresAt(session.expiresAt());
        return toDomain(repository.save(entity));
    }

    private ExternalSession toDomain(ExternalSessionJpaEntity entity) {
        return new ExternalSession(
                entity.getUserId(),
                entity.getExpiresAt(),
                cipher.decrypt(entity.getUserId(), entity.getEncryptedTokenBundle()));
    }
}

