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
 *
 * TASK-197 Stage 2 adds a fourth component to all four copies, which strengthens
 * the case for that task without changing the objection to doing it here.
 */
@ConfigurationProperties(prefix = "ministore.internal-token")
public record InternalTokenProperties(
    String issuer,

    /** The dashboard's audience: a human acting through the admin app. */
    String audience,

    /**
     * The service audience, TASK-197. A machine acting as itself, with no user
     * behind it. Separate from `audience` so the two can never be confused, and
     * so a service token cannot inherit a dashboard token's permissions.
     */
    String serviceAudience,

    String publicKeyPath
) {
}
