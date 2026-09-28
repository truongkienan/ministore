package com.ministore.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The internal issuer's public half. The gateway needs no private key — it only
 * verifies. Public keys are not secrets, which is why reading the PEM directly is
 * acceptable and JWKS can wait for Phase 16-17. See Change Log v3.6.
 */
@ConfigurationProperties(prefix = "ministore.internal-token")
public record InternalTokenProperties(
    String issuer,
    String audience,
    String publicKeyPath
) {
}
