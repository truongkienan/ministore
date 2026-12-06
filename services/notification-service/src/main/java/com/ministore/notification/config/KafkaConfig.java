package com.ministore.notification.config;

import org.springframework.context.annotation.Configuration;

/**
 * The topics notification-service consumes — TASK-113.
 *
 * ---------------------------------------------------------------------------
 * IT DECLARES NO NewTopic AT ALL, AND THAT IS THE PROJECT'S RULE.
 * ---------------------------------------------------------------------------
 * A topic is declared by the service that OWNS it: order-service declares
 * `order-events`, payment-service declares `payment-events`. This service only
 * reads them. Declaring a `NewTopic` here would let notification-service
 * create a topic that nobody publishes to if a name were ever misspelled, and
 * the misspelling would look healthy.
 *
 * v11.6 records the other half of that reasoning: `auto.create.topics.enable`
 * is false on this broker, so an unknown topic is a loud failure rather than a
 * silent empty stream.
 *
 * ---------------------------------------------------------------------------
 * ONE CONSUMER GROUP PER TOPIC, NAMED FOR THIS SERVICE.
 * ---------------------------------------------------------------------------
 * `kafka-events.md` fixes the convention as `<service>.<topic>`, and the
 * groups it lists for this service are exactly these two. Sharing one group
 * across both topics would work and would make the offsets harder to reason
 * about: a reset of one would move the other.
 */
@Configuration
public class KafkaConfig {

    /** Owned and declared by order-service. */
    public static final String ORDER_EVENTS = "order-events";

    /** Owned and declared by payment-service. */
    public static final String PAYMENT_EVENTS = "payment-events";

    public static final String ORDER_EVENTS_GROUP = "notification-service.order-events";
    public static final String PAYMENT_EVENTS_GROUP = "notification-service.payment-events";
}
