package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.application.port.out.LocalSessionRepository;
import com.unibio.identity.domain.model.LocalSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class LocalSessionPersistenceAdapter implements LocalSessionRepository {

    private final LocalSessionSpringDataRepository repository;

    @Override
    public Optional<LocalSession> findByTokenHash(String tokenHash) {
        return repository.findById(tokenHash).map(LocalSessionPersistenceMapper::toDomain);
    }

    @Override
    public List<LocalSession> findAllByUserIdForUpdate(UUID userId) {
        return repository.findAllByUserIdForUpdate(userId).stream()
                .map(LocalSessionPersistenceMapper::toDomain)
                .toList();
    }

    @Override
    public LocalSession save(LocalSession session) {
        return LocalSessionPersistenceMapper.toDomain(
                repository.save(LocalSessionPersistenceMapper.toEntity(session)));
    }
}
