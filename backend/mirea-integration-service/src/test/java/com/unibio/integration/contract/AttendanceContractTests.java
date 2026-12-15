package com.unibio.integration.contract;

import com.unibio.integration.grpc.contract.AttendanceDispatchStatus;
import com.unibio.integration.grpc.contract.AttendanceResultCode;
import com.unibio.integration.grpc.contract.AttendanceSource;
import com.unibio.integration.grpc.contract.SubmitAttendanceRequest;
import com.unibio.integration.grpc.contract.SubmitAttendanceResponse;
import com.unibio.integration.grpc.contract.UniversityIntegrationServiceGrpc;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AttendanceContractTests {

    @Test
    void exposesVersionedSubmitAttendanceMethod() {
        assertThat(UniversityIntegrationServiceGrpc.getSubmitAttendanceMethod().getFullMethodName())
                .isEqualTo("unibio.integration.v1.UniversityIntegrationService/SubmitAttendance");
    }

    @Test
    void buildsAttendanceRequestAndResponse() {
        SubmitAttendanceRequest request = SubmitAttendanceRequest.newBuilder()
                .setOperationId("operation-1")
                .setUserId("user-1")
                .setQrPayload("test-qr")
                .setDispatchAssertion("test-dispatch-assertion")
                .build();
        SubmitAttendanceResponse response = SubmitAttendanceResponse.newBuilder()
                .setOperationId(request.getOperationId())
                .setStatus(AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_CONFIRMED)
                .setSource(AttendanceSource.ATTENDANCE_SOURCE_PULSE)
                .setResultCode(AttendanceResultCode.ATTENDANCE_RESULT_CODE_CONFIRMED)
                .setReceipt("lesson-1")
                .setMessage("Подтверждено")
                .build();

        assertThat(request.getDispatchAssertion()).isEqualTo("test-dispatch-assertion");
        assertThat(response.hasReceipt()).isTrue();
        assertThat(response.getReceipt()).isEqualTo("lesson-1");
        assertThat(response.getStatus()).isEqualTo(AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_CONFIRMED);
    }
}
