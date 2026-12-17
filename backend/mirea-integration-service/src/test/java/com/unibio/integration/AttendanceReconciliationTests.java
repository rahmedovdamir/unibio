package com.unibio.integration;

import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.application.port.out.UniversityAttendancePort;
import com.unibio.integration.application.port.out.UpstreamOperationRepository;
import com.unibio.integration.application.service.AttendanceReconciliationService;
import com.unibio.integration.domain.model.AttendanceDispatchStatus;
import com.unibio.integration.domain.model.AttendanceOperationDigest;
import com.unibio.integration.domain.model.UpstreamOperation;
import com.unibio.integration.domain.model.UpstreamOperationState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {"grpc.server.port=0", "unibio.integration.mode=mock",
        "spring.datasource.url=jdbc:h2:mem:reconciliation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect"})
class AttendanceReconciliationTests {
    @Autowired UpstreamOperationRepository operations;
    @Autowired UniversityAttendancePort university;
    @Autowired AttendanceReconciliationService reconciliation;
    @Autowired JdbcTemplate db;
    @Autowired com.unibio.integration.adapter.out.persistence.IntegrationDataCleanup cleanup;

    @Test void cleanupRemovesExpiredExternalSessionButPreservesDeduplicationRecord() {
        UUID operation = UUID.randomUUID(), user = UUID.randomUUID();
        var now = Instant.now();
        var expired = java.sql.Timestamp.from(now.minusSeconds(9 * 86400L));
        var digest = "d".repeat(43);
        var record = UpstreamOperation.dispatching(operation, user, digest, expired.toInstant());
        assertThat(operations.start(record)).isTrue();
        db.update("INSERT INTO external_sessions (user_id, encrypted_token_bundle, key_ref, expires_at) VALUES (?, ?, 'mock', ?)",
                user, new byte[]{1, 2, 3}, expired);
        db.update("INSERT INTO credential_login_locks (account_hash, touched_at) VALUES (?, ?)", "a".repeat(64), expired);
        db.update("""
                INSERT INTO credential_login_attempts (reference_hash, browser_binding_hash, account_hash, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """, "b".repeat(64), "c".repeat(64), "a".repeat(64), expired, expired);
        cleanup.run(now);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM external_sessions WHERE user_id = ?", Integer.class, user)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM credential_login_locks WHERE account_hash = ?", Integer.class, "a".repeat(64))).isZero();
        assertThat(operations.findById(operation)).isPresent();
        assertThat(operations.findById(operation).orElseThrow().message()).isNull();
        assertThat(operations.start(record)).isFalse();
    }

    @Test void durableLocalDenialCanBeReconciledWithoutAnUpstreamReceipt() {
        var id = UUID.randomUUID(); var user = UUID.randomUUID();
        var digest = "d".repeat(43);
        var operation = UpstreamOperation.dispatching(id, user, digest, Instant.now());
        assertThat(operations.start(operation)).isTrue();
        operations.complete(operation.complete(com.unibio.integration.domain.model.AttendanceDispatchResult.rejected(
                com.unibio.integration.domain.model.IntegrationSource.INTEGRATION,
                com.unibio.integration.domain.model.AttendanceResultCode.AUTH_REQUIRED, null), Instant.now()));
        assertThat(reconciliation.lookup(id, user, digest).status()).isEqualTo(AttendanceDispatchStatus.REJECTED);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM mock_attendance_receipts WHERE operation_id = ?", Integer.class, id)).isZero();
        assertThat(operations.start(operation)).isFalse();
    }

    @Test void readOnlyLookupUsesBoundDurableReceiptEvenBeforeLocalCompletion() {
        UUID operation = UUID.randomUUID(), user = UUID.randomUUID();
        String qr = UUID.randomUUID().toString();
        String digest = AttendanceOperationDigest.of(operation, user, qr);
        var record = UpstreamOperation.dispatching(operation, user, digest, Instant.now());
        assertThat(operations.start(record)).isTrue();
        assertThat(operations.start(record)).isFalse();
        assertThat(reconciliation.lookup(operation, user, digest).status()).isEqualTo(AttendanceDispatchStatus.UNKNOWN);
        var authority = university.submit(new SubmitAttendanceCommand(operation, user, qr));
        assertThat(authority.status()).isEqualTo(AttendanceDispatchStatus.CONFIRMED);
        assertThat(reconciliation.lookup(operation, user, digest).receipt()).isEqualTo(authority.receipt());
        assertThat(reconciliation.lookup(operation, user, digest).receipt()).isEqualTo(authority.receipt());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM mock_attendance_receipts WHERE operation_id = ?", Integer.class, operation)).isEqualTo(1);
        assertThat(operations.findById(operation).orElseThrow().state()).isEqualTo(UpstreamOperationState.DISPATCHING);
        assertThatThrownBy(() -> reconciliation.lookup(operation, UUID.randomUUID(), digest)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reconciliation.lookup(operation, user, "x".repeat(43))).isInstanceOf(IllegalArgumentException.class);
    }
}
