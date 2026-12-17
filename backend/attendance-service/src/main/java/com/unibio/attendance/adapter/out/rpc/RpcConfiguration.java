package com.unibio.attendance.adapter.out.rpc;

import com.unibio.verification.grpc.contract.VerificationServiceGrpc;
import com.unibio.identity.grpc.contract.SessionServiceGrpc;
import com.unibio.integration.grpc.contract.UniversityIntegrationServiceGrpc;
import com.unibio.integration.grpc.contract.UniversityScheduleServiceGrpc;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import java.io.File;
import java.util.stream.Stream;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
class RpcConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    ManagedChannel identityChannel(RpcProperties properties, Clock clock) { return channel(properties.getIdentity(), clock); }
    @Bean(destroyMethod = "shutdownNow")
    ManagedChannel integrationChannel(RpcProperties properties, Clock clock) { return channel(properties.getIntegration(), clock); }
    @Bean(destroyMethod = "shutdownNow")
    ManagedChannel biometricChannel(RpcProperties properties, Clock clock) { return channel(properties.getBiometric(), clock); }
    @Bean SessionServiceGrpc.SessionServiceBlockingStub identityStub(ManagedChannel identityChannel) {
        return SessionServiceGrpc.newBlockingStub(identityChannel);
    }
    @Bean UniversityIntegrationServiceGrpc.UniversityIntegrationServiceBlockingStub universityStub(ManagedChannel integrationChannel) {
        return UniversityIntegrationServiceGrpc.newBlockingStub(integrationChannel);
    }
    @Bean UniversityScheduleServiceGrpc.UniversityScheduleServiceBlockingStub scheduleStub(ManagedChannel integrationChannel) {
        return UniversityScheduleServiceGrpc.newBlockingStub(integrationChannel);
    }
    @Bean VerificationServiceGrpc.VerificationServiceBlockingStub verificationStub(ManagedChannel biometricChannel) {
        return VerificationServiceGrpc.newBlockingStub(biometricChannel);
    }
    private static ManagedChannel channel(RpcProperties.Endpoint endpoint, Clock clock) {
        var signer = JwtSupport.encoder(endpoint.getSigningKey());
        ClientInterceptor identity = new ClientInterceptor() {
            @Override public <Q, S> ClientCall<Q, S> interceptCall(MethodDescriptor<Q, S> method, CallOptions options, Channel next) {
                return new ForwardingClientCall.SimpleForwardingClientCall<>(next.newCall(method, options)) {
                    @Override public void start(Listener<S> listener, Metadata headers) {
                        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
                                "Bearer " + JwtSupport.serviceIdentity(signer, endpoint.getAudience(), clock));
                        super.start(listener, headers);
                    }
                };
            }
        };
        return transport(endpoint).maxInboundMessageSize(2 * 1024 * 1024).intercept(identity).build();
    }
    private static ManagedChannelBuilder<?> transport(RpcProperties.Endpoint endpoint) {
        var material = Stream.of(endpoint.getCa(), endpoint.getCertificate(), endpoint.getPrivateKey());
        if (!endpoint.isMtlsRequired()) {
            if (material.anyMatch(value -> !value.isBlank())) throw new IllegalStateException("RPC certificates without mTLS");
            return ManagedChannelBuilder.forAddress(endpoint.getHost(), endpoint.getPort()).usePlaintext();
        }
        if (material.anyMatch(String::isBlank)) throw new IllegalStateException("Incomplete RPC mTLS");
        try {
            var tls = GrpcSslContexts.forClient().trustManager(new File(endpoint.getCa()))
                    .keyManager(new File(endpoint.getCertificate()), new File(endpoint.getPrivateKey())).build();
            return NettyChannelBuilder.forAddress(endpoint.getHost(), endpoint.getPort()).sslContext(tls);
        } catch (javax.net.ssl.SSLException invalid) {
            throw new IllegalStateException("Invalid RPC mTLS configuration");
        }
    }
}
