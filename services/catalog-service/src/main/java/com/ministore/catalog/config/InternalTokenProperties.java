package com.ministore.catalog.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The internal issuer's public half. catalog-service only ever verifies an
 * internal token — it never mints one — so there is no private key here.
 * Reads the same three .env values the gateway does.
 */
@ConfigurationProperties(prefix = "ministore.internal-token")
public record InternalTokenProperties(
    String issuer,
    String audience,
    String publicKeyPath
) {
}
