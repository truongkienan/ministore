package com.ministore.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The storefront issuer, for TASK-094's list-my-orders and TASK-095's tracking.
 *
 * order-service is the first service to hold BOTH this and
 * InternalTokenProperties — see Change Log v8.9. Every service before it serves
 * one account domain; orders are placed by customers and managed from the
 * dashboard, so it needs both.
 */
@ConfigurationProperties(prefix = "ministore.customer-token")
public record CustomerTokenProperties(
    String issuer,
    String audience,
    String publicKeyPath
) {
}
