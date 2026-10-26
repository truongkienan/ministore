package com.ministore.cart.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * `database-design.md` sets the customer cart TTL at 90 days and the guest cart
 * at 30. Both live here even though TASK-084 only writes customer carts, so
 * TASK-086 adds no configuration — only a code path.
 *
 * Expiry is a sliding window: every write re-applies EXPIRE, so an active cart
 * never dies and an abandoned one clears itself. No cleanup job exists, and the
 * design says none is needed.
 */
@ConfigurationProperties(prefix = "ministore.cart")
public record CartProperties(
    Duration customerTtl,
    Duration guestTtl,

    /**
     * Per-line ceiling. Not a stock check — stock is validated at checkout
     * (TASK-085 flags it, checkout enforces it). This only stops a client
     * writing an absurd integer into Redis.
     */
    int maxQuantityPerLine
) {
}
