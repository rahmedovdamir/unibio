package com.unibio.identity.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface UserSpringDataRepository extends JpaRepository<UserJpaEntity, UUID> {
}
