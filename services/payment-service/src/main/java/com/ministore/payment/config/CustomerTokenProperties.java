package com.ministore.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The storefront issuer — TASK-105.
 *
 * payment-service serves ONE account domain, unlike order-service next door:
 * a shopper pays for their own order, and nothing on the dashboard creates or
 * captures a payment. So there is no InternalTokenProperties here, and adding
 * one would mean deciding that staff can take money on a customer's behalf,
 * which is a product question nobody has asked.
 */
@ConfigurationProperties(prefix = "ministore.customer-token")
public record CustomerTokenProperties(
    String issuer,
    String audience,
    String publicKeyPath
) {
}
