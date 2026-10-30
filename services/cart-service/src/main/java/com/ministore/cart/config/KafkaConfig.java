package com.ministore.cart.config;

/**
 * The topic cart-service listens to. No @Bean here at all.
 *
 * No NewTopic: order-events belongs to order-service, which declares it. A
 * consumer that creates its producer's topic can silently create it with the
 * wrong partition count and break the ordering guarantee that keying depends on.
 *
 * No @EnableScheduling either, unlike every other service's KafkaConfig —
 * cart-service has no outbox and no relay to schedule, because it publishes
 * nothing.
 */
public final class KafkaConfig {

    public static final String ORDER_EVENTS = "order-events";

    private KafkaConfig() {
    }
}
