package com.ministore.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The two REST upstreams checkout reads from, TASK-091.
 *
 * Both are called with the customer's own propagated token rather than a service
 * token: they are user-initiated reads of the caller's own data, and both
 * services' decoders trust the customer key pair. catalog and inventory are the
 * opposite case — see ServiceTokenProperties and GrpcClientConfig.
 *
 * Resolved through platform DNS with no registry (Q-002), like every other
 * service-to-service URI here.
 */
@ConfigurationProperties(prefix = "ministore.upstream")
public record UpstreamProperties(
    String cartBaseUrl,
    String customerBaseUrl,

    /**
     * A customer is waiting on checkout, so a stalled upstream must not hold the
     * request thread. Deliberately the same as the gRPC clients' deadline: four
     * calls on one path, and a different limit per transport would make the
     * worst case hard to reason about.
     */
    Duration timeout
) {
}
