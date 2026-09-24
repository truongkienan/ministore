package com.ministore.internalidentity.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Bound from ministore.bootstrap-admin.*; scanned via @ConfigurationPropertiesScan. */
@ConfigurationProperties(prefix = "ministore.bootstrap-admin")
public record BootstrapAdminProperties(
    boolean enabled,
    String username,
    String email,
    String fullName,
    String password
) {
}
