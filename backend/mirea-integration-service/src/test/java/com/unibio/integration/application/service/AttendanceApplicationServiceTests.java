package com.unibio.integration.application.service;

import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.application.port.out.UniversityAttendancePort;
import com.unibio.integration.application.port.out.UpstreamOperationRepository;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.domain.model.AttendanceDispatchStatus;
import com.unibio.integration.domain.model.AttendanceResultCode;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.domain.model.UpstreamOperation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AttendanceApplicationServiceTests {

    @Mock
    private UniversityAttendancePort universityAttendance;

    @Mock
    private UpstreamOperationRepository operations;

    private AttendanceApplicationService service;

    @BeforeEach
    void setUp() {
        service = new AttendanceApplicationService(universityAttendance, operations);
    }

    @Test
    void dispatchesAndCompletesNewOperation() {
        SubmitAttendanceCommand command = command();
        AttendanceDispatchResult confirmed = AttendanceDispatchResult.confirmed(
                IntegrationSource.PULSE, "lesson-1", "Подтверждено");
        when(operations.findById(command.operationId())).thenReturn(Optional.empty());
        when(operations.start(any())).thenReturn(true);
        when(universityAttendance.submit(command)).thenReturn(confirmed);
        when(operations.complete(any())).thenAnswer(invocation -> invocation.getArgument(0));

        AttendanceDispatchResult result = service.submit(command);

        assertThat(result.status()).isEqualTo(AttendanceDispatchStatus.CONFIRMED);
        assertThat(result.receipt()).isEqualTo("lesson-1");
        verify(operations).complete(any(UpstreamOperation.class));
    }

    @Test
    void doesNotRepeatDispatchForExistingOperation() {
        SubmitAttendanceCommand command = command();
        UpstreamOperation existing = UpstreamOperation.dispatching(
                command.operationId(), command.userId(),
                com.unibio.integration.domain.model.AttendanceOperationDigest.of(
                        command.operationId(), command.userId(), command.qrPayload()), Instant.now());
        when(operations.findById(command.operationId())).thenReturn(Optional.of(existing));

        AttendanceDispatchResult result = service.submit(command);

        assertThat(result.status()).isEqualTo(AttendanceDispatchStatus.UNKNOWN);
        assertThat(result.code()).isEqualTo(AttendanceResultCode.OPERATION_IN_PROGRESS);
        verify(universityAttendance, never()).submit(any());
    }

    @Test
    void convertsUnexpectedFailureToUnknown() {
        SubmitAttendanceCommand command = command();
        when(operations.findById(command.operationId())).thenReturn(Optional.empty());
        when(operations.start(any())).thenReturn(true);
        when(universityAttendance.submit(command)).thenThrow(new IllegalStateException("sensitive upstream detail"));
        when(operations.complete(any())).thenAnswer(invocation -> invocation.getArgument(0));

        AttendanceDispatchResult result = service.submit(command);

        assertThat(result.status()).isEqualTo(AttendanceDispatchStatus.UNKNOWN);
        assertThat(result.message()).doesNotContain("sensitive");
    }

    @Test
    void rejectsReuseOfOperationIdByAnotherUser() {
        SubmitAttendanceCommand command = command();
        UpstreamOperation existing = UpstreamOperation.dispatching(
                command.operationId(), UUID.randomUUID(), "another-digest", Instant.now());
        when(operations.findById(command.operationId())).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.submit(command))
                .isInstanceOf(IllegalArgumentException.class);
        verify(universityAttendance, never()).submit(any());
    }

    @Test
    void rejectsReuseOfOperationIdWithAnotherQr() {
        SubmitAttendanceCommand command = command();
        UpstreamOperation existing = UpstreamOperation.dispatching(command.operationId(), command.userId(),
                com.unibio.integration.domain.model.AttendanceOperationDigest.of(
                        command.operationId(), command.userId(), "another-qr"), Instant.now());
        when(operations.findById(command.operationId())).thenReturn(Optional.of(existing));
        assertThatThrownBy(() -> service.submit(command)).isInstanceOf(IllegalArgumentException.class);
        verify(universityAttendance, never()).submit(any());
    }

    @Test
    void rejectsLegacyOperationWithoutDigestWithoutRedispatch() {
        SubmitAttendanceCommand command = command();
        when(operations.findById(command.operationId())).thenReturn(Optional.of(
                UpstreamOperation.dispatching(command.operationId(), command.userId(), null, Instant.now())));
        assertThatThrownBy(() -> service.submit(command)).isInstanceOf(IllegalArgumentException.class);
        verify(universityAttendance, never()).submit(any());
    }

    private SubmitAttendanceCommand command() {
        return new SubmitAttendanceCommand(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "https://pulse.mirea.ru/selfapprove?token=5f123f84-20c4-4ca2-9f62-99f9f5750001");
    }
}

