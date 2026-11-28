package com.ministore.customer.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The internal issuer's public half, for TASK-205's staff customer listing.
 *
 * A DIFFERENT KEY PAIR FROM THE CUSTOMER ONE — that is the whole point, and the
 * reason one decoder cannot serve both chains. `authentication.md`: "the
 * separation is enforced by cryptography rather than by remembering to write an
 * `if`."
 *
 * THIS IS NOT A WEAKENING OF THE TWO-DOMAIN RULE, and it is worth being explicit
 * because the rule is absolute and this looks adjacent to it. The rule is that
 * customer ACCOUNTS must never reach the dashboard and internal accounts never
 * the storefront — it governs accounts and tokens, not which service holds which
 * data. internal-identity seeds `customer:read` onto ORDER_MANAGER precisely so
 * staff can look a customer up, and order-service has served both chains since
 * TASK-096 for the same reason. A staff member reading a customer's record
 * through an internal token is the rule working, not an exception to it.
 */
@ConfigurationProperties(prefix = "ministore.internal-token")
public record InternalTokenProperties(
    String issuer,

    /** The dashboard's audience: a human acting through the admin app. */
    String audience,

    /**
     * The service audience, TASK-197. Accepted for the same reason
     * order-service accepts it: a machine-to-machine caller holding a service
     * token may legitimately need this read, and refusing it here would mean
     * discovering that at the worst moment.
     */
    String serviceAudience,

    String publicKeyPath
) {
}
