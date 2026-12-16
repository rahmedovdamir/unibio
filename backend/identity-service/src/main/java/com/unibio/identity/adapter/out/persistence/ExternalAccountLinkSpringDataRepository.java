package com.unibio.identity.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

interface ExternalAccountLinkSpringDataRepository
        extends JpaRepository<ExternalAccountLinkJpaEntity, ExternalAccountLinkJpaId> {

    Optional<ExternalAccountLinkJpaEntity> findFirstByUserIdOrderByLinkedAtDesc(UUID userId);
}
