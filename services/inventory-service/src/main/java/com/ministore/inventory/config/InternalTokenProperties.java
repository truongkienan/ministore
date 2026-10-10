package com.ministore.inventory.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The internal issuer's public half. inventory-service only verifies internal
 * tokens; it never mints one, so there is no private key.
 *
 * Fourth copy of this pair, after api-gateway, internal-identity and catalog.
 * Extracting it to common would mean the bean exists wherever common is on the
 * classpath, which collides with the decoders catalog and the gateway already
 * define — so extraction means refactoring those two in the same commit, and
 * belongs in its own task rather than inside a stock-query one.
 */
@ConfigurationProperties(prefix = "ministore.internal-token")
public record InternalTokenProperties(
    String issuer,
    String audience,
    String publicKeyPath
) {
}
