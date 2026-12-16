package com.unibio.identity.adapter.out.university;

import com.unibio.integration.grpc.contract.UniversityIdentityServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class IntegrationGrpcClientConfiguration {

    @Bean(destroyMethod = "shutdownNow")
    ManagedChannel integrationChannel(IntegrationGrpcClientProperties properties) {
        return NettyChannelBuilder.forAddress(properties.getHost(), properties.getPort())
                .usePlaintext()
                .build();
    }

    @Bean
    UniversityIdentityServiceGrpc.UniversityIdentityServiceBlockingStub universityIdentityStub(
            ManagedChannel integrationChannel,
            ServiceIdentityTokenProvider tokenProvider) {
        return UniversityIdentityServiceGrpc.newBlockingStub(integrationChannel)
                .withInterceptors(new ServiceIdentityClientInterceptor(tokenProvider));
    }
}
