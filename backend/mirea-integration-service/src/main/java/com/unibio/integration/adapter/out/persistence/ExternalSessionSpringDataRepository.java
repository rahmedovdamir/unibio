package com.unibio.integration.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface ExternalSessionSpringDataRepository extends JpaRepository<ExternalSessionJpaEntity, UUID> {
}

