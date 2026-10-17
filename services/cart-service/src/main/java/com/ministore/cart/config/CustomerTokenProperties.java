package com.ministore.cart.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The storefront issuer. cart-service is the SECOND service to verify customer
 * tokens, after customer-service — the other three decoders in the project
 * (api-gateway, catalog, inventory) trust the internal issuer instead.
 *
 * Fifth copy of this pair overall. v6.3 declined extraction to common for a
 * concrete reason that still holds — a bean in common would exist wherever
 * common is on the classpath and collide with the services defining their own —
 * but with two token domains now in play, extraction would have to support
 * both, which is an argument for a task rather than a quick move.
 */
@ConfigurationProperties(prefix = "ministore.customer-token")
public record CustomerTokenProperties(
    String issuer,
    String audience,
    String publicKeyPath
) {
}
