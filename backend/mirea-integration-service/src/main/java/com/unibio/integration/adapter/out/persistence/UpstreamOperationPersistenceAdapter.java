package com.unibio.integration.adapter.out.persistence;

import com.unibio.integration.application.port.out.UpstreamOperationRepository;
import com.unibio.integration.domain.model.UpstreamOperation;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class UpstreamOperationPersistenceAdapter implements UpstreamOperationRepository {

    private final UpstreamOperationSpringDataRepository repository;
    private final JdbcTemplate jdbc;

    @Override
    public Optional<UpstreamOperation> findById(UUID operationId) {
        return repository.findById(operationId).map(UpstreamOperationPersistenceAdapter::toDomain);
    }

    @Override
    public boolean start(UpstreamOperation operation) {
        // Атомарный INSERT: в гонке второй caller не может получить право отправки записи.
        return jdbc.update("""
                INSERT INTO upstream_operations (attempt_id, user_id, request_digest, state, source, result_code,
                    external_receipt, result_message, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, operation.operationId(), operation.userId(), operation.requestDigest(), operation.state().name(),
                operation.source().name(), operation.resultCode().name(), operation.externalReceipt(), operation.message(),
                Timestamp.from(operation.updatedAt())) == 1;
    }

    @Override
    public UpstreamOperation complete(UpstreamOperation operation) {
        UpstreamOperationJpaEntity entity = repository.findById(operation.operationId())
                .orElseThrow(() -> new IllegalStateException("Upstream operation must exist before completion"));
        return toDomain(repository.save(toEntity(entity, operation)));
    }

    private static UpstreamOperationJpaEntity toEntity(
            UpstreamOperationJpaEntity entity, UpstreamOperation operation) {
        entity.setAttemptId(operation.operationId());
        entity.setUserId(operation.userId());
        entity.setRequestDigest(operation.requestDigest());
        entity.setState(operation.state());
        entity.setSource(operation.source());
        entity.setResultCode(operation.resultCode());
        entity.setExternalReceipt(operation.externalReceipt());
        entity.setResultMessage(operation.message());
        entity.setUpdatedAt(operation.updatedAt());
        return entity;
    }

    private static UpstreamOperation toDomain(UpstreamOperationJpaEntity entity) {
        return new UpstreamOperation(
                entity.getAttemptId(),
                entity.getUserId(),
                entity.getRequestDigest(),
                entity.getState(),
                entity.getSource(),
                entity.getResultCode(),
                entity.getExternalReceipt(),
                entity.getResultMessage(),
                entity.getUpdatedAt());
    }
}

