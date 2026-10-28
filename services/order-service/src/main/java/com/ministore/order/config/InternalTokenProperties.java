package com.ministore.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The internal issuer's public half, for TASK-096's dashboard order management.
 *
 * A DIFFERENT key pair from the customer one — that is the whole point, and the
 * reason one decoder cannot serve both chains. authentication.md: "the
 * separation is enforced by cryptography rather than by remembering to write an
 * `if`."
 */
@ConfigurationProperties(prefix = "ministore.internal-token")
public record InternalTokenProperties(
    String issuer,

    /** The dashboard's audience: a human acting through the admin app. */
    String audience,

    /**
     * The service audience, TASK-197. Accepted because a future saga step may
     * call this service machine-to-machine — TASK-097 coordinates order,
     * inventory and payment, and the participants hold service tokens.
     */
    String serviceAudience,

    String publicKeyPath
) {
}
