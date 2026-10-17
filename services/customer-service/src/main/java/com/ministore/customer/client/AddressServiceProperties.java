package com.ministore.customer.client;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Resolved through platform DNS with no registry — the decision TASK-033
 * recorded and architecture.md documents.
 */
@ConfigurationProperties(prefix = "ministore.address-service")
public record AddressServiceProperties(
    String baseUrl
) {
}
