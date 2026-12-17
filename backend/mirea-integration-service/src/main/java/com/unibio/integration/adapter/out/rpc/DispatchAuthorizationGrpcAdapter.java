package com.unibio.integration.adapter.out.rpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.integration.application.port.out.DispatchAuthorizationPort;
import com.unibio.verification.grpc.contract.AuthorizeDispatchRequest;
import com.unibio.verification.grpc.contract.VerificationServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import org.springframework.beans.factory.ObjectProvider;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import java.io.File;
import java.util.stream.Stream;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public final class DispatchAuthorizationGrpcAdapter implements DispatchAuthorizationPort {
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private final ManagedChannel channel;
    private final VerificationServiceGrpc.VerificationServiceBlockingStub stub;
    private final SecretKeySpec key;
    private final Clock clock;
    private final ObjectMapper json;
    private final Tracer tracer;

    public DispatchAuthorizationGrpcAdapter(@Value("${unibio.integration.dispatch-biometric.host}") String host,
                                            @Value("${unibio.integration.dispatch-biometric.port}") int port,
                                            @Value("${unibio.integration.dispatch-biometric.signing-key}") String encoded,
                                            @Value("${unibio.integration.dispatch-biometric.mtls-required:false}") boolean mtls,
                                            @Value("${unibio.integration.dispatch-biometric.ca:}") String ca,
                                            @Value("${unibio.integration.dispatch-biometric.certificate:}") String cert,
                                            @Value("${unibio.integration.dispatch-biometric.private-key:}") String privateKey,
                                            @Value("${management.tracing.enabled:false}") boolean tracing,
                                            ObjectProvider<OpenTelemetry> telemetry,
                                            Clock clock, ObjectMapper json) {
        var bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length < 32) throw new IllegalArgumentException("Authorizer key is too short");
        this.key = new SecretKeySpec(bytes, "HmacSHA256");
        this.clock = clock;
        this.json = json;
        this.tracer = tracing ? telemetry.getIfAvailable(OpenTelemetry::noop).getTracer("unibio.verification.grpc") : null;
        this.channel = transport(host, port, mtls, ca, cert, privateKey).disableRetry().maxInboundMessageSize(4096).build();
        this.stub = VerificationServiceGrpc.newBlockingStub(channel);
    }

    @Override public Decision authorize(Intent intent) {
        if (!java.util.Set.of("mock", "pulse").contains(intent.environment()) || !clock.instant().isBefore(intent.expiresAt())) return Decision.DENIED;
        Span span = tracer == null ? Span.getInvalid()
                : tracer.spanBuilder("unibio.dispatch.authorize.client").setSpanKind(SpanKind.CLIENT).startSpan();
        try (var scope = span.makeCurrent()) {
            Metadata headers = new Metadata();
            headers.put(AUTHORIZATION, "Bearer " + serviceIdentity());
            if (span.getSpanContext().isValid()) {
                W3CTraceContextPropagator.getInstance().inject(io.opentelemetry.context.Context.current(), headers,
                        (carrier, name, value) -> {
                            if ("traceparent".equals(name)) carrier.put(
                                    Metadata.Key.of("traceparent", Metadata.ASCII_STRING_MARSHALLER), value);
                        });
            }
            var reply = stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                    .withDeadlineAfter(3, TimeUnit.SECONDS).authorizeDispatch(AuthorizeDispatchRequest.newBuilder()
                    .setVerificationId(intent.verificationId().toString()).setSubjectId(intent.subjectId().toString())
                    .setOperationId(intent.operationId().toString()).setOperationDigest(intent.digest())
                    .setSessionBinding(intent.sessionBinding()).setTemplateVersionId(intent.versionId().toString())
                    .setConsentId(intent.consentId().toString()).setEnvironment(intent.environment()).build());
            return reply.getAuthorized() ? Decision.AUTHORIZED : Decision.UNKNOWN;
        } catch (StatusRuntimeException exception) {
            span.setStatus(StatusCode.ERROR);
            return switch (exception.getStatus().getCode()) {
                case PERMISSION_DENIED, UNAUTHENTICATED, NOT_FOUND, FAILED_PRECONDITION, INVALID_ARGUMENT -> Decision.DENIED;
                default -> Decision.UNKNOWN;
            };
        } catch (RuntimeException error) {
            span.setStatus(StatusCode.ERROR);
            throw error;
        } finally {
            span.end();
        }
    }

    private String serviceIdentity() {
        try {
            long now = clock.instant().getEpochSecond();
            var b64 = Base64.getUrlEncoder().withoutPadding();
            String header = b64.encodeToString("{\"alg\":\"HS256\"}".getBytes(StandardCharsets.US_ASCII));
            String payload = b64.encodeToString(json.writeValueAsBytes(Map.of("iss", "unibio-internal",
                    "sub", "mirea-integration-service", "aud", List.of("biometric-dispatch"),
                    "iat", now, "exp", now + 30, "purpose", "attendance.finalize")));
            String joined = header + "." + payload;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return joined + "." + b64.encodeToString(mac.doFinal(joined.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception exception) {
            throw new IllegalStateException("Authorizer credential unavailable");
        }
    }

    private static ManagedChannelBuilder<?> transport(String host, int port, boolean mtls, String ca, String cert, String key) {
        var material = Stream.of(ca, cert, key);
        if (!mtls) {
            if (material.anyMatch(value -> !value.isBlank())) throw new IllegalStateException("Authorizer certificates without mTLS");
            return ManagedChannelBuilder.forAddress(host, port).usePlaintext();
        }
        if (material.anyMatch(String::isBlank)) throw new IllegalStateException("Incomplete authorizer mTLS");
        try {
            var tls = GrpcSslContexts.forClient().trustManager(new File(ca)).keyManager(new File(cert), new File(key)).build();
            return NettyChannelBuilder.forAddress(host, port).sslContext(tls);
        } catch (javax.net.ssl.SSLException invalid) {
            throw new IllegalStateException("Invalid authorizer mTLS configuration");
        }
    }

    @PreDestroy void close() { channel.shutdownNow(); }
}
