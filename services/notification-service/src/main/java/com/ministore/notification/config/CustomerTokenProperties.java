package com.ministore.notification.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The storefront issuer — TASK-115.
 *
 * notification-service serves ONE account domain: a shopper reads their own
 * notifications, and nothing on the dashboard reads them. So there is no
 * InternalTokenProperties here, and adding one would mean deciding that staff
 * can read a customer's messages, which no task has asked for.
 */
@ConfigurationProperties(prefix = "ministore.customer-token")
public record CustomerTokenProperties(
    String issuer,
    String audience,
    String publicKeyPath
) {
}
