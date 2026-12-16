package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.application.port.out.ExternalAccountLinkRepository;
import com.unibio.identity.domain.model.ExternalAccountLink;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class ExternalAccountLinkPersistenceAdapter implements ExternalAccountLinkRepository {

    private final ExternalAccountLinkSpringDataRepository repository;

    @Override
    public Optional<ExternalAccountLink> findByIssuerAndExternalSubject(String issuer, String externalSubject) {
        return repository.findById(new ExternalAccountLinkJpaId(issuer, externalSubject))
                .map(ExternalAccountLinkPersistenceMapper::toDomain);
    }

    @Override
    public Optional<ExternalAccountLink> findByUserId(UUID userId) {
        return repository.findFirstByUserIdOrderByLinkedAtDesc(userId)
                .map(ExternalAccountLinkPersistenceMapper::toDomain);
    }

    @Override
    public ExternalAccountLink save(ExternalAccountLink link) {
        return ExternalAccountLinkPersistenceMapper.toDomain(
                repository.save(ExternalAccountLinkPersistenceMapper.toEntity(link)));
    }
}
