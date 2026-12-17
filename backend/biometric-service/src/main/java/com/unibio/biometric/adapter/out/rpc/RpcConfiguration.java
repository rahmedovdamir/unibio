package com.unibio.biometric.adapter.out.rpc;

import com.unibio.engine.grpc.contract.BiometricEngineGrpc;
import com.unibio.identity.grpc.contract.SessionServiceGrpc;
import com.unibio.integration.grpc.contract.EnrollmentPhotoServiceGrpc;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;

import javax.net.ssl.SSLException;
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
    ManagedChannel engineChannel(RpcProperties properties, Clock clock) { return channel(properties.getEngine(), clock); }
    @Bean SessionServiceGrpc.SessionServiceBlockingStub identityStub(ManagedChannel identityChannel) {
        return SessionServiceGrpc.newBlockingStub(identityChannel);
    }
    @Bean EnrollmentPhotoServiceGrpc.EnrollmentPhotoServiceBlockingStub photoStub(ManagedChannel integrationChannel) {
        return EnrollmentPhotoServiceGrpc.newBlockingStub(integrationChannel);
    }
    @Bean BiometricEngineGrpc.BiometricEngineBlockingStub engineStub(ManagedChannel engineChannel) {
        return BiometricEngineGrpc.newBlockingStub(engineChannel);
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
        var tls = Stream.of(endpoint.getCa(), endpoint.getCertificate(), endpoint.getPrivateKey());
        if (!endpoint.isMtlsRequired()) {
            if (tls.anyMatch(value -> value != null && !value.isBlank())) {
                throw new IllegalStateException("RPC certificates provided without enabling mTLS");
            }
            return ManagedChannelBuilder.forAddress(endpoint.getHost(), endpoint.getPort()).usePlaintext();
        }
        if (tls.anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalStateException("Incomplete RPC mTLS configuration");
        }
        try {
            var context = GrpcSslContexts.forClient().trustManager(new File(endpoint.getCa()))
                    .keyManager(new File(endpoint.getCertificate()), new File(endpoint.getPrivateKey())).build();
            // Netty сверяет имя endpoint с SAN. Переопределения authority нет.
            return NettyChannelBuilder.forAddress(endpoint.getHost(), endpoint.getPort()).sslContext(context);
        } catch (SSLException | IllegalArgumentException invalid) {
            throw new IllegalStateException("Invalid RPC mTLS material");
        }
    }
}
