package com.unibio.integration.application.port.out;

import com.unibio.integration.domain.model.ExternalSession;

import java.util.Optional;
import java.util.UUID;

public interface ExternalSessionRepository {

    Optional<ExternalSession> findByUserId(UUID userId);

    ExternalSession save(ExternalSession session);
}

