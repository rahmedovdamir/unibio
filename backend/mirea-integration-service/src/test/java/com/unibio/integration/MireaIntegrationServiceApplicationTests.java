package com.unibio.integration;

import com.unibio.integration.adapter.in.grpc.UniversityIntegrationGrpcController;
import com.unibio.integration.adapter.in.grpc.security.GrpcSecurityProperties;
import com.unibio.integration.adapter.in.grpc.security.ServiceIdentityInterceptor;
import com.unibio.integration.application.port.out.ExternalSessionRepository;
import com.unibio.integration.application.port.out.UpstreamOperationRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "grpc.server.port=0",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration"
})
class MireaIntegrationServiceApplicationTests {

    @MockitoBean
    private UpstreamOperationRepository operations;

    @MockitoBean
    private ExternalSessionRepository sessions;

    @MockitoBean
    private com.unibio.integration.application.port.out.CredentialLoginAttemptRepository loginAttempts;

    @MockitoBean
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Autowired
    private ApplicationContext context;

    @Test
    void startsGrpcServerWithSecurityAndBoundProperties() {
        assertThat(context.getBean(UniversityIntegrationGrpcController.class)).isNotNull();
        assertThat(context.getBean(ServiceIdentityInterceptor.class)).isNotNull();
        GrpcSecurityProperties properties = context.getBean(GrpcSecurityProperties.class);
        assertThat(properties.getServiceIdentity().getSubject()).isEqualTo("attendance-service");
        assertThat(properties.getDispatchAssertion().getIssuer()).isEqualTo("biometric-service");
    }
}
