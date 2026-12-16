package com.unibio.integration.contract;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.integration.adapter.in.grpc.UniversityIdentityGrpcController;
import com.unibio.integration.adapter.in.grpc.security.GrpcSecurityProperties;
import com.unibio.integration.adapter.in.grpc.security.ServiceIdentityInterceptor;
import com.unibio.integration.adapter.in.grpc.security.ServiceIdentityVerifier;
import com.unibio.integration.adapter.out.upstream.mock.MockUniversityIdentityAdapter;
import com.unibio.integration.adapter.out.upstream.mock.MockUniversityIdentityProperties;
import com.unibio.integration.application.port.in.StartUniversityLoginCommand;
import com.unibio.integration.application.service.UniversityIdentityApplicationService;
import com.unibio.integration.domain.model.UniversityAuthorizationResponse;
import com.unibio.integration.grpc.contract.CompleteLoginRequest;
import com.unibio.integration.grpc.contract.CompleteLoginResponse;
import com.unibio.integration.grpc.contract.GetVerifiedProfileRequest;
import com.unibio.integration.grpc.contract.GetVerifiedProfileResponse;
import com.unibio.integration.grpc.contract.StartLoginRequest;
import com.unibio.integration.grpc.contract.StartLoginResponse;
import com.unibio.integration.grpc.contract.UniversityIdentityServiceGrpc;
import com.unibio.integration.grpc.contract.UniversityIdentitySource;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UniversityIdentityGrpcContractTests {

    private static final Instant NOW = Instant.parse("2026-12-16T08:00:00Z");
    private static final URI CALLBACK = URI.create("http://localhost:8081/api/v1/auth/mirea/callback");
    private static final String STATE = "state-contract-test";
    private static final String SERVICE_KEY = Base64.getEncoder().encodeToString(
            "service-identity-contract-test-key-32".getBytes(StandardCharsets.UTF_8));
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of(
            "authorization", Metadata.ASCII_STRING_MARSHALLER);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private ManagedChannel channel;
    private Server server;
    private MockUniversityIdentityAdapter mockIdentity;

    @BeforeEach
    void setUp() throws Exception {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        mockIdentity = new MockUniversityIdentityAdapter(new MockUniversityIdentityProperties(), clock);
        UniversityIdentityApplicationService identityService = new UniversityIdentityApplicationService(mockIdentity);
        UniversityIdentityGrpcController controller = new UniversityIdentityGrpcController(
                identityService, identityService, identityService);
        GrpcSecurityProperties properties = new GrpcSecurityProperties();
        properties.getServiceIdentity().setIssuer("unibio-internal");
        properties.getServiceIdentity().setAudience("mirea-integration-service");
        properties.getServiceIdentity().setSubject("attendance-service");
        properties.getServiceIdentity().setIdentitySubject("identity-service");
        properties.getServiceIdentity().setSigningKey(SERVICE_KEY);
        properties.getServiceIdentity().setMaxTokenTtl(Duration.ofMinutes(5));
        ServiceIdentityInterceptor interceptor = new ServiceIdentityInterceptor(
                new ServiceIdentityVerifier(properties, clock));

        String serverName = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(ServerInterceptors.intercept(controller, interceptor))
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
    void completesMockLoginAndReturnsMinimalVerifiedProfile() {
        StartLoginResponse start = authenticatedClient("identity-service").startLogin(StartLoginRequest.newBuilder()
                .setState(STATE)
                .setRedirectUri(CALLBACK.toString())
                .build());
        String requestId = start.getAuthorizationUrl().substring(start.getAuthorizationUrl().indexOf("request=") + 8);
        UniversityAuthorizationResponse authorization = mockIdentity.authorizationResponse(requestId);

        CompleteLoginResponse completed = authenticatedClient("identity-service").completeLogin(
                CompleteLoginRequest.newBuilder()
                        .setAuthorizationCode(authorization.authorizationCode())
                        .setState(authorization.state())
                        .setRedirectUri(CALLBACK.toString())
                        .build());
        GetVerifiedProfileResponse profile = authenticatedClient("identity-service").getVerifiedProfile(
                GetVerifiedProfileRequest.newBuilder()
                        .setProfileReference(completed.getProfileReference())
                        .setIssuer(completed.getIssuer())
                        .setExternalSubject(completed.getExternalSubject())
                        .build());

        assertThat(completed.getSource()).isEqualTo(UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK);
        assertThat(completed.getIssuer()).isEqualTo("mock.identity.unibio.local");
        assertThat(completed.getExternalSubject()).isEqualTo("mock-student-001");
        assertThat(profile.getSource()).isEqualTo(UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK);
        assertThat(profile.getDisplayName()).isEqualTo("Mock Student");
        assertStatus(Status.Code.PERMISSION_DENIED, () -> authenticatedClient("identity-service").completeLogin(
                CompleteLoginRequest.newBuilder()
                        .setAuthorizationCode(authorization.authorizationCode())
                        .setState(authorization.state())
                        .setRedirectUri(CALLBACK.toString())
                        .build()));
    }

    @Test
    void attendanceIdentityCannotCallUniversityIdentityRpc() {
        StartLoginRequest request = StartLoginRequest.newBuilder()
                .setState(STATE)
                .setRedirectUri(CALLBACK.toString())
                .build();

        assertStatus(Status.Code.PERMISSION_DENIED,
                () -> authenticatedClient("attendance-service").startLogin(request));
        assertStatus(Status.Code.UNAUTHENTICATED, () -> client().startLogin(request));
    }

    private UniversityIdentityServiceGrpc.UniversityIdentityServiceBlockingStub client() {
        return UniversityIdentityServiceGrpc.newBlockingStub(channel);
    }

    private UniversityIdentityServiceGrpc.UniversityIdentityServiceBlockingStub authenticatedClient(String subject) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("iss", "unibio-internal");
        claims.put("aud", "mirea-integration-service");
        claims.put("sub", subject);
        claims.put("iat", NOW.minusSeconds(5).getEpochSecond());
        claims.put("exp", NOW.plusSeconds(60).getEpochSecond());
        Metadata metadata = new Metadata();
        metadata.put(AUTHORIZATION, "Bearer " + sign(claims));
        return client().withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata));
    }

    private static String sign(Map<String, Object> claims) {
        try {
            String header = encode(OBJECT_MAPPER.writeValueAsBytes(Map.of("alg", "HS256", "typ", "JWT")));
            String payload = encode(OBJECT_MAPPER.writeValueAsBytes(claims));
            String content = header + "." + payload;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getDecoder().decode(SERVICE_KEY), "HmacSHA256"));
            return content + "." + encode(mac.doFinal(content.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static void assertStatus(Status.Code expected, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(StatusRuntimeException.class,
                exception -> assertThat(exception.getStatus().getCode()).isEqualTo(expected));
    }
}
