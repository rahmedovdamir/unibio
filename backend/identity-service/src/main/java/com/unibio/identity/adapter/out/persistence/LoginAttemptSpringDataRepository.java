package com.unibio.identity.adapter.out.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

interface LoginAttemptSpringDataRepository extends JpaRepository<LoginAttemptJpaEntity, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select attempt from LoginAttemptJpaEntity attempt where attempt.stateHash = :stateHash")
    Optional<LoginAttemptJpaEntity> findByStateHashForUpdate(@Param("stateHash") String stateHash);
}
