package com.unibio.integration.adapter.out.persistence;

import com.unibio.integration.domain.model.AttendanceResultCode;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.domain.model.UpstreamOperationState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "upstream_operations")
class UpstreamOperationJpaEntity {

    @Id
    @Column(name = "attempt_id", nullable = false)
    private UUID attemptId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "request_digest", length = 43)
    private String requestDigest;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UpstreamOperationState state;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private IntegrationSource source;

    @Enumerated(EnumType.STRING)
    @Column(name = "result_code", nullable = false)
    private AttendanceResultCode resultCode;

    @Column(name = "external_receipt")
    private String externalReceipt;

    @Column(name = "result_message", length = 500)
    private String resultMessage;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}

