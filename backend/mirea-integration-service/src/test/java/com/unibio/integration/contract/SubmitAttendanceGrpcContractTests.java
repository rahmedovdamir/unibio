package com.unibio.integration.contract;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.integration.adapter.in.grpc.UniversityIntegrationGrpcController;
import com.unibio.integration.adapter.in.grpc.security.DispatchAssertionVerifier;
import com.unibio.integration.adapter.in.grpc.security.GrpcSecurityProperties;
import com.unibio.integration.adapter.in.grpc.security.ServiceIdentityInterceptor;
import com.unibio.integration.adapter.in.grpc.security.ServiceIdentityVerifier;
import com.unibio.integration.application.port.in.SubmitAttendanceCommand;
import com.unibio.integration.application.port.in.SubmitAttendanceUseCase;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.grpc.contract.AttendanceDispatchStatus;
import com.unibio.integration.grpc.contract.AttendanceResultCode;
import com.unibio.integration.grpc.contract.AttendanceSource;
import com.unibio.integration.grpc.contract.SubmitAttendanceRequest;
import com.unibio.integration.grpc.contract.SubmitAttendanceResponse;
import com.unibio.integration.grpc.contract.UniversityIntegrationServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.ServerInterceptors;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SubmitAttendanceGrpcContractTests {

    private static final UUID OPERATION_ID = UUID.fromString("5f123f84-20c4-4ca2-9f62-99f9f5750001");
    private static final UUID USER_ID = UUID.fromString("5f123f84-20c4-4ca2-9f62-99f9f5750002");
    private static final String QR_PAYLOAD =
            "https://pulse.mirea.ru/selfapprove?token=5f123f84-20c4-4ca2-9f62-99f9f5750003";
    private static final Instant NOW = Instant.parse("2026-12-16T08:00:00Z");
    private static final String SERVICE_KEY = Base64.getEncoder().encodeToString(
            "service-identity-contract-test-key-32".getBytes(StandardCharsets.UTF_8));
    private static final String DISPATCH_KEY = Base64.getEncoder().encodeToString(
            "dispatch-assertion-contract-test-key-32".getBytes(StandardCharsets.UTF_8));
    private static final String OTHER_KEY = Base64.getEncoder().encodeToString(
            "another-contract-test-signing-key-32".getBytes(StandardCharsets.UTF_8));
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of(
            "authorization", Metadata.ASCII_STRING_MARSHALLER);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Mock
    private SubmitAttendanceUseCase submitAttendance;

    @Mock
    private com.unibio.integration.application.service.AttendanceReconciliationService reconciliation;

    private ManagedChannel channel;
    private Server server;
    private GrpcSecurityProperties properties;

    @BeforeEach
    void setUp() throws Exception {
        properties = securityProperties();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        UniversityIntegrationGrpcController controller = new UniversityIntegrationGrpcController(
                submitAttendance, new DispatchAssertionVerifier(properties, clock), qr -> "a".repeat(64), reconciliation);
        ServiceIdentityInterceptor identityInterceptor = new ServiceIdentityInterceptor(
                new ServiceIdentityVerifier(properties, clock));

        String serverName = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(ServerInterceptors.intercept(controller, identityInterceptor))
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
    }

    @AfterEach
    void tearDown() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void submitsAttendanceAndMapsConfirmedResult() {
        when(submitAttendance.submit(any(), any())).thenReturn(AttendanceDispatchResult.confirmed(
                IntegrationSource.PULSE, "lesson-1", "Подтверждено"));

        SubmitAttendanceResponse response = authenticatedClient().submitAttendance(validRequest());

        assertThat(response.getOperationId()).isEqualTo(OPERATION_ID.toString());
        assertThat(response.getStatus()).isEqualTo(AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_CONFIRMED);
        assertThat(response.getSource()).isEqualTo(AttendanceSource.ATTENDANCE_SOURCE_PULSE);
        assertThat(response.getResultCode()).isEqualTo(AttendanceResultCode.ATTENDANCE_RESULT_CODE_CONFIRMED);
        assertThat(response.hasReceipt()).isTrue();
        assertThat(response.getReceipt()).isEqualTo("lesson-1");
        assertThat(response.getMessage()).isEqualTo("Подтверждено");

        ArgumentCaptor<SubmitAttendanceCommand> command = ArgumentCaptor.forClass(SubmitAttendanceCommand.class);
        verify(submitAttendance).submit(command.capture(), any());
        assertThat(command.getValue().operationId()).isEqualTo(OPERATION_ID);
        assertThat(command.getValue().userId()).isEqualTo(USER_ID);
        assertThat(command.getValue().qrPayload()).isEqualTo(QR_PAYLOAD);
    }

    @Test
    void qrValidationIsReadOnlyAndRequiresAttendanceIdentity() {
        var request = com.unibio.integration.grpc.contract.ValidateAttendanceQrRequest.newBuilder().setQrPayload(QR_PAYLOAD).build();
        assertThat(authenticatedClient().validateAttendanceQr(request).getQrFingerprint()).isEqualTo("a".repeat(64));
        assertThatThrownBy(() -> UniversityIntegrationServiceGrpc.newBlockingStub(channel).validateAttendanceQr(request))
                .isInstanceOfSatisfying(StatusRuntimeException.class, exception ->
                        assertThat(exception.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED));
        verifyNoInteractions(submitAttendance);
    }

    @ParameterizedTest
    @MethodSource("domainResults")
    void mapsDomainResults(
            AttendanceDispatchResult domainResult,
            AttendanceDispatchStatus status,
            AttendanceSource source,
            AttendanceResultCode code) {
        when(submitAttendance.submit(any(), any())).thenReturn(domainResult);

        SubmitAttendanceResponse response = authenticatedClient().submitAttendance(validRequest());

        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getSource()).isEqualTo(source);
        assertThat(response.getResultCode()).isEqualTo(code);
        assertThat(response.hasReceipt()).isEqualTo(domainResult.receipt() != null);
        assertThat(response.getMessage()).isEqualTo(domainResult.message());
    }

    @Test
    void resultLookupRequiresAttendanceIdentityAndNeverSubmits() {
        var request = com.unibio.integration.grpc.contract.GetAttendanceResultRequest.newBuilder()
                .setOperationId(OPERATION_ID.toString()).setUserId(USER_ID.toString())
                .setOperationDigest(operationDigest(OPERATION_ID, USER_ID, QR_PAYLOAD)).build();
        assertStatus(Status.Code.UNAUTHENTICATED, () -> client().getAttendanceResult(request));
        var wrong = serviceClaims();
        wrong.put("sub", "biometric-service");
        assertStatus(Status.Code.PERMISSION_DENIED, () -> authenticatedClient(sign(SERVICE_KEY, wrong)).getAttendanceResult(request));
        verifyNoInteractions(reconciliation, submitAttendance);
        when(reconciliation.lookup(OPERATION_ID, USER_ID, request.getOperationDigest())).thenReturn(
                AttendanceDispatchResult.confirmed(IntegrationSource.MOCK, "stored-receipt", null));
        assertThat(authenticatedClient().getAttendanceResult(request).getReceipt()).isEqualTo("stored-receipt");
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsMissingServiceIdentity() {
        assertStatus(Status.Code.UNAUTHENTICATED,
                () -> client().submitAttendance(validRequest()));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsServiceTokenWithInvalidSignature() {
        String token = sign(OTHER_KEY, serviceClaims());

        assertStatus(Status.Code.UNAUTHENTICATED,
                () -> authenticatedClient(token).submitAttendance(validRequest()));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsAnotherAuthenticatedService() {
        Map<String, Object> claims = serviceClaims();
        claims.put("sub", "biometric-service");

        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient(sign(SERVICE_KEY, claims)).submitAttendance(validRequest()));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsMissingDispatchAssertion() {
        SubmitAttendanceRequest request = requestBuilder().build();

        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient().submitAttendance(request));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsDispatchAssertionWithInvalidSignature() {
        SubmitAttendanceRequest request = requestBuilder()
                .setDispatchAssertion(sign(OTHER_KEY, dispatchClaims()))
                .build();

        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient().submitAttendance(request));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsExpiredDispatchAssertion() {
        Map<String, Object> claims = dispatchClaims();
        claims.put("iat", NOW.minusSeconds(120).getEpochSecond());
        claims.put("exp", NOW.minusSeconds(60).getEpochSecond());
        SubmitAttendanceRequest request = requestBuilder()
                .setDispatchAssertion(sign(DISPATCH_KEY, claims))
                .build();

        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient().submitAttendance(request));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsAssertionForAnotherOperation() {
        SubmitAttendanceRequest request = validRequest().toBuilder()
                .setOperationId(UUID.randomUUID().toString())
                .build();

        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient().submitAttendance(request));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsAssertionForAnotherUser() {
        SubmitAttendanceRequest request = validRequest().toBuilder()
                .setUserId(UUID.randomUUID().toString())
                .build();

        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient().submitAttendance(request));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsAssertionAfterQrChanged() {
        SubmitAttendanceRequest request = validRequest().toBuilder()
                .setQrPayload(QR_PAYLOAD + "-changed")
                .build();

        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient().submitAttendance(request));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsMockAssertionInPulseEnvironment() {
        properties.getDispatchAssertion().setEnvironment("pulse");
        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient().submitAttendance(validRequest()));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsAssertionWithoutEnvironment() {
        Map<String, Object> claims = dispatchClaims();
        claims.remove("environment");
        var request = requestBuilder().setDispatchAssertion(sign(DISPATCH_KEY, claims)).build();
        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient().submitAttendance(request));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void rejectsMalformedIdentifiersBeforeUseCase() {
        SubmitAttendanceRequest request = validRequest().toBuilder()
                .setOperationId("not-a-uuid")
                .build();

        assertStatus(Status.Code.INVALID_ARGUMENT,
                () -> authenticatedClient().submitAttendance(request));
        verifyNoInteractions(submitAttendance);
    }

    @Test
    void mapsOperationConflictWithoutInternalDetails() {
        when(submitAttendance.submit(any(), any())).thenThrow(new IllegalArgumentException("sensitive conflict"));

        assertThatThrownBy(() -> authenticatedClient().submitAttendance(validRequest()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, exception -> {
                    assertThat(exception.getStatus().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION);
                    assertThat(exception.getStatus().getDescription()).doesNotContain("sensitive");
                });
    }

    private static Stream<Arguments> domainResults() {
        return Stream.of(
                Arguments.of(
                        AttendanceDispatchResult.confirmed(IntegrationSource.MOCK, "mock-1", "Тест"),
                        AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_CONFIRMED,
                        AttendanceSource.ATTENDANCE_SOURCE_MOCK,
                        AttendanceResultCode.ATTENDANCE_RESULT_CODE_CONFIRMED),
                Arguments.of(
                        AttendanceDispatchResult.rejected(
                                IntegrationSource.PULSE,
                                com.unibio.integration.domain.model.AttendanceResultCode.SESSION_EXPIRED,
                                "Сессия истекла"),
                        AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_REJECTED,
                        AttendanceSource.ATTENDANCE_SOURCE_PULSE,
                        AttendanceResultCode.ATTENDANCE_RESULT_CODE_SESSION_EXPIRED),
                Arguments.of(
                        AttendanceDispatchResult.unknown(
                                IntegrationSource.INTEGRATION,
                                com.unibio.integration.domain.model.AttendanceResultCode.UNKNOWN,
                                "Результат неизвестен"),
                        AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_UNKNOWN,
                        AttendanceSource.ATTENDANCE_SOURCE_INTEGRATION,
                        AttendanceResultCode.ATTENDANCE_RESULT_CODE_UNKNOWN),
                Arguments.of(
                        AttendanceDispatchResult.unknown(
                                IntegrationSource.INTEGRATION,
                                com.unibio.integration.domain.model.AttendanceResultCode.OPERATION_IN_PROGRESS,
                                "Операция выполняется"),
                        AttendanceDispatchStatus.ATTENDANCE_DISPATCH_STATUS_UNKNOWN,
                        AttendanceSource.ATTENDANCE_SOURCE_INTEGRATION,
                        AttendanceResultCode.ATTENDANCE_RESULT_CODE_OPERATION_IN_PROGRESS));
    }

    private SubmitAttendanceRequest validRequest() {
        return requestBuilder().setDispatchAssertion(sign(DISPATCH_KEY, dispatchClaims())).build();
    }

    private SubmitAttendanceRequest.Builder requestBuilder() {
        return SubmitAttendanceRequest.newBuilder()
                .setOperationId(OPERATION_ID.toString())
                .setUserId(USER_ID.toString())
                .setQrPayload(QR_PAYLOAD);
    }

    private UniversityIntegrationServiceGrpc.UniversityIntegrationServiceBlockingStub client() {
        return UniversityIntegrationServiceGrpc.newBlockingStub(channel);
    }

    private UniversityIntegrationServiceGrpc.UniversityIntegrationServiceBlockingStub authenticatedClient() {
        return authenticatedClient(sign(SERVICE_KEY, serviceClaims()));
    }

    private UniversityIntegrationServiceGrpc.UniversityIntegrationServiceBlockingStub authenticatedClient(
            String token) {
        Metadata metadata = new Metadata();
        metadata.put(AUTHORIZATION, "Bearer " + token);
        return client().withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata));
    }

    private static Map<String, Object> serviceClaims() {
        Map<String, Object> claims = new HashMap<>();
        claims.put("iss", "unibio-internal");
        claims.put("aud", "mirea-integration-service");
        claims.put("sub", "attendance-service");
        claims.put("iat", NOW.minusSeconds(5).getEpochSecond());
        claims.put("exp", NOW.plusSeconds(60).getEpochSecond());
        return claims;
    }

    private static Map<String, Object> dispatchClaims() {
        Map<String, Object> claims = new HashMap<>();
        claims.put("iss", "biometric-service");
        claims.put("aud", "mirea-integration-service");
        claims.put("sub", USER_ID.toString());
        claims.put("jti", UUID.randomUUID().toString());
        claims.put("iat", NOW.minusSeconds(5).getEpochSecond());
        claims.put("exp", NOW.plusSeconds(14).getEpochSecond());
        claims.put("purpose", "attendance.dispatch.intent");
        claims.put("session_binding", "a".repeat(64));
        claims.put("template_version", UUID.randomUUID().toString());
        claims.put("consent_id", UUID.randomUUID().toString());
        claims.put("environment", "mock");
        claims.put("operation_id", OPERATION_ID.toString());
        claims.put("operation_digest", operationDigest(OPERATION_ID, USER_ID, QR_PAYLOAD));
        return claims;
    }

    private static GrpcSecurityProperties securityProperties() {
        GrpcSecurityProperties properties = new GrpcSecurityProperties();
        properties.getServiceIdentity().setIssuer("unibio-internal");
        properties.getServiceIdentity().setAudience("mirea-integration-service");
        properties.getServiceIdentity().setSubject("attendance-service");
        properties.getServiceIdentity().setSigningKey(SERVICE_KEY);
        properties.getServiceIdentity().setMaxTokenTtl(Duration.ofMinutes(5));
        properties.getDispatchAssertion().setIssuer("biometric-service");
        properties.getDispatchAssertion().setAudience("mirea-integration-service");
        properties.getDispatchAssertion().setSigningKey(DISPATCH_KEY);
        properties.getDispatchAssertion().setMaxTokenTtl(Duration.ofSeconds(60));
        return properties;
    }

    private static String operationDigest(UUID operationId, UUID userId, String qrPayload) {
        try {
            String canonical = operationId + "\n" + userId + "\n" + qrPayload;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String sign(String base64Key, Map<String, Object> claims) {
        try {
            String header = encode(OBJECT_MAPPER.writeValueAsBytes(Map.of("alg", "HS256", "typ", "JWT")));
            String payload = encode(OBJECT_MAPPER.writeValueAsBytes(claims));
            String content = header + "." + payload;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getDecoder().decode(base64Key), "HmacSHA256"));
            return content + "." + encode(mac.doFinal(content.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private void assertStatus(Status.Code expected, Executable call) {
        assertThatThrownBy(call::execute).isInstanceOfSatisfying(StatusRuntimeException.class,
                exception -> assertThat(exception.getStatus().getCode()).isEqualTo(expected));
    }
}
