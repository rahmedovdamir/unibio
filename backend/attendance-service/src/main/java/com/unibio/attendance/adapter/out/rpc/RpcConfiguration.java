package com.unibio.attendance.adapter.out.rpc;

import com.unibio.verification.grpc.contract.VerificationServiceGrpc;
import com.unibio.identity.grpc.contract.SessionServiceGrpc;
import com.unibio.integration.grpc.contract.UniversityIntegrationServiceGrpc;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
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
        return ManagedChannelBuilder.forAddress(endpoint.getHost(), endpoint.getPort()).usePlaintext()
                .maxInboundMessageSize(2 * 1024 * 1024).intercept(identity).build();
    }
}
