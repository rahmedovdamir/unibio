package com.unibio.integration;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class MireaIntegrationServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(MireaIntegrationServiceApplication.class, args);
    }
}

