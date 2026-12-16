package com.unibio.identity.adapter.out.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

interface LocalSessionSpringDataRepository extends JpaRepository<LocalSessionJpaEntity, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select session from LocalSessionJpaEntity session where session.userId = :userId")
    List<LocalSessionJpaEntity> findAllByUserIdForUpdate(@Param("userId") UUID userId);
}
