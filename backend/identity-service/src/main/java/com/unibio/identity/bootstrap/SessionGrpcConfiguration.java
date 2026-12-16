package com.unibio.identity.bootstrap;

import com.unibio.identity.adapter.in.grpc.SessionGrpcController;
import com.unibio.identity.adapter.in.grpc.SessionServiceIdentityInterceptor;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;

@Configuration
class SessionGrpcConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    @ConditionalOnProperty(name = "unibio.identity.internal.enabled", havingValue = "true", matchIfMissing = true)
    Server sessionGrpcServer(@Value("${unibio.identity.internal.port:9093}") int port,
                            SessionGrpcController controller, SessionServiceIdentityInterceptor security) throws IOException {
        return NettyServerBuilder.forPort(port).maxInboundMessageSize(4096)
                .addService(controller).intercept(security).build().start();
    }
}
