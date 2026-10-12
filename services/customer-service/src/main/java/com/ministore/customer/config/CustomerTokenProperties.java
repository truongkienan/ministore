package com.ministore.customer.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The CUSTOMER issuer's public half, not the internal one. This is the first
 * service in the project to verify a storefront token: catalog, inventory and
 * the gateway all trust the internal issuer's key alone, and the gateway's
 * securityMatcher covers only /api/v1/internal/** and /api/v1/admin/**, so a
 * customer route reaches this service unauthenticated and must be verified here.
 */
@ConfigurationProperties(prefix = "ministore.customer-token")
public record CustomerTokenProperties(
    String issuer,
    String audience,
    String publicKeyPath
) {
}
