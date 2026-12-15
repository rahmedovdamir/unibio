package com.unibio.integration.application.port.out;

import com.unibio.integration.domain.model.UpstreamOperation;

import java.util.Optional;
import java.util.UUID;

public interface UpstreamOperationRepository {

    Optional<UpstreamOperation> findById(UUID operationId);

    boolean start(UpstreamOperation operation);

    UpstreamOperation complete(UpstreamOperation operation);
}

