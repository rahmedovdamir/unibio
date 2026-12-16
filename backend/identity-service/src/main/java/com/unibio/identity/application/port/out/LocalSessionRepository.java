package com.unibio.identity.application.port.out;

import com.unibio.identity.domain.model.LocalSession;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LocalSessionRepository {

    Optional<LocalSession> findByTokenHash(String tokenHash);

    List<LocalSession> findAllByUserIdForUpdate(UUID userId);

    LocalSession save(LocalSession session);
}
