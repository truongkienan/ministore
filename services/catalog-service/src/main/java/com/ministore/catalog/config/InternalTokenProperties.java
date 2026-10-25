package com.ministore.catalog.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The internal issuer's public half. catalog-service only ever verifies an
 * internal token — it never mints one — so there is no private key here.
 * Reads the same .env values the gateway does.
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
