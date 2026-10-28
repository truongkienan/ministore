package com.ministore.common.client;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Credentials for obtaining a service token, TASK-197 Stage 3. Resolved through
 * platform DNS with no registry, like every other service-to-service URI here.
 *
 * The secret arrives from the environment and is never written to a file in this
 * repository — `infra/.env` holds the value, `.env.example` holds `replace-me`,
 * and only its BCrypt hash exists in internal-identity's `service_clients`.
 *
 * Moved here by TASK-200. A consumer must name it explicitly with
 * @EnableConfigurationProperties: @ConfigurationPropertiesScan on an application
 * class scans that application's own package, and this one is not under it.
 * Binding silently to all-null fields is the failure that would otherwise follow.
 */
@ConfigurationProperties(prefix = "ministore.service-token")
public record ServiceTokenProperties(
    String baseUrl,
    String clientId,
    String clientSecret,

    /**
     * How far ahead of expiry to renew. Without it, a token fetched with one
     * second left passes the freshness check and then fails on arrival at
     * catalog — a race that would show up as rare, unreproducible 401s.
     */
    Duration renewBefore
) {
}
