package com.ministore.internalidentity.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "ministore.auth")
public record AuthProperties(
    String issuer,
    String audience,
    String privateKeyPath,
    String publicKeyPath,
    Duration accessTokenTtl,
    Duration refreshTokenTtl,
    int passwordMinLength
) {
}
