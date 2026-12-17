package com.unibio.biometric.bootstrap;

import com.unibio.biometric.adapter.in.grpc.VerificationGrpcController;
import com.unibio.biometric.adapter.in.grpc.VerificationServiceIdentityInterceptor;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import java.io.File;
import java.net.InetSocketAddress;
import java.util.stream.Stream;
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
                                  VerificationGrpcController controller, VerificationServiceIdentityInterceptor security,
                                  @Value("${biometric.internal.bind-address:127.0.0.1}") String bindAddress,
                                  @Value("${biometric.internal.mtls-required:false}") boolean mtls,
                                  @Value("${biometric.internal.ca:}") String ca,
                                  @Value("${biometric.internal.certificate:}") String cert,
                                  @Value("${biometric.internal.private-key:}") String key) throws IOException {
        var builder = NettyServerBuilder.forAddress(new InetSocketAddress(bindAddress, port)).maxInboundMessageSize(4096)
                .addService(controller).intercept(security);
        if (mtls) {
            if (Stream.of(ca, cert, key).anyMatch(String::isBlank)) throw new IllegalStateException("Incomplete verification mTLS");
            builder.sslContext(GrpcSslContexts.forServer(new File(cert), new File(key))
                    .trustManager(new File(ca)).clientAuth(ClientAuth.REQUIRE).build());
        } else if (Stream.of(ca, cert, key).anyMatch(value -> !value.isBlank())) {
            throw new IllegalStateException("Verification certificates without mTLS");
        }
        return builder.build().start();
    }
}
