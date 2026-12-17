package com.unibio.attendance.adapter.out.rpc;

import com.unibio.attendance.domain.Attempt;
import com.unibio.integration.grpc.contract.*;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;

class UniversityAttendanceGrpcAdapterTests {
    @Test void onlyMatchingPulseConfirmationIsAcceptedAndUnavailableIsNotRetried() throws Exception {
        var attempt = new Attempt(UUID.randomUUID(), UUID.randomUUID(), "a".repeat(64), "k", "d", "f", "DISPATCHING", UUID.randomUUID(), Instant.now().plusSeconds(60), null, null, null);
        var reply = new AtomicReference<>(SubmitAttendanceResponse.newBuilder().setOperationId(attempt.id().toString())
                .setStatus(AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_CONFIRMED)
                .setSource(AttendanceSource.ATTENDANCE_SOURCE_PULSE).setReceipt("lesson-1")
                .setResultCode(AttendanceResultCode.ATTENDANCE_RESULT_CODE_CONFIRMED).build());
        var calls = new AtomicInteger();
        String name = InProcessServerBuilder.generateName();
        var server = InProcessServerBuilder.forName(name).directExecutor().addService(new UniversityIntegrationServiceGrpc.UniversityIntegrationServiceImplBase() {
            @Override public void submitAttendance(SubmitAttendanceRequest request, StreamObserver<SubmitAttendanceResponse> observer) {
                calls.incrementAndGet();
                assertThat(request.getOperationId()).isEqualTo(attempt.id().toString());
                assertThat(request.getUserId()).isEqualTo(attempt.subjectId().toString());
                assertThat(request.getQrPayload()).isEqualTo("exact-qr");
                assertThat(request.getDispatchAssertion()).isEqualTo("assertion");
                if (reply.get() == null) observer.onError(Status.UNAVAILABLE.asRuntimeException());
                else { observer.onNext(reply.get()); observer.onCompleted(); }
            }
        }).build().start();
        var channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        try {
            var adapter = new UniversityAttendanceGrpcAdapter(UniversityIntegrationServiceGrpc.newBlockingStub(channel));
            assertThat(adapter.submit(attempt, "exact-qr", "assertion").state()).isEqualTo("CONFIRMED");
            var valid = reply.get();
            reply.set(valid.toBuilder().setSource(AttendanceSource.ATTENDANCE_SOURCE_MOCK).build());
            assertThat(adapter.submit(attempt, "exact-qr", "assertion").state()).isEqualTo("UNKNOWN");
            reply.set(valid.toBuilder().setOperationId(UUID.randomUUID().toString()).build());
            assertThat(adapter.submit(attempt, "exact-qr", "assertion").state()).isEqualTo("UNKNOWN");
            reply.set(valid.toBuilder().clearReceipt().build());
            var confirmed = adapter.submit(attempt, "exact-qr", "assertion");
            assertThat(confirmed.state()).isEqualTo("CONFIRMED");
            assertThat(confirmed.receipt()).isNull();
            reply.set(valid.toBuilder().clearResultCode().build());
            assertThat(adapter.submit(attempt, "exact-qr", "assertion").state()).isEqualTo("UNKNOWN");
            int before = calls.get(); reply.set(null);
            assertThat(adapter.submit(attempt, "exact-qr", "assertion").state()).isEqualTo("UNKNOWN");
            assertThat(calls.get()).isEqualTo(before + 1);
        } finally { channel.shutdownNow(); server.shutdownNow(); }
    }
}
