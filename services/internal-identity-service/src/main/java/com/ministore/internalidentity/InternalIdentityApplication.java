package com.ministore.internalidentity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class InternalIdentityApplication {

    public static void main(String[] args) {
        SpringApplication.run(InternalIdentityApplication.class, args);
    }
}
