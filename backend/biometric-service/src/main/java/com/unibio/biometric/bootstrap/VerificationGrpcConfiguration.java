package com.unibio.biometric.bootstrap;

import com.unibio.biometric.adapter.in.grpc.VerificationGrpcController;
import com.unibio.biometric.adapter.in.grpc.VerificationServiceIdentityInterceptor;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;

@Configuration
class VerificationGrpcConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    @ConditionalOnProperty(name = "biometric.internal.enabled", havingValue = "true", matchIfMissing = true)
    Server verificationGrpcServer(@Value("${biometric.internal.port:9094}") int port,
                                  VerificationGrpcController controller, VerificationServiceIdentityInterceptor security) throws IOException {
        return NettyServerBuilder.forPort(port).maxInboundMessageSize(4096)
                .addService(controller).intercept(security).build().start();
    }
}
