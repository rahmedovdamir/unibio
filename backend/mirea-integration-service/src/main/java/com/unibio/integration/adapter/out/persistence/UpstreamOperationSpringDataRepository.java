package com.unibio.integration.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface UpstreamOperationSpringDataRepository extends JpaRepository<UpstreamOperationJpaEntity, UUID> {
}

