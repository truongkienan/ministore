package com.ministore.order.domain;

/**
 * What an outbox row is about, and therefore which topic it belongs on.
 *
 * `outbox_events.aggregate_type` is a VARCHAR(50) and was written as the literal
 * "ORDER" until TASK-096 Stage B added a second kind of row. An enum rather than
 * two string constants, because the relay now routes on this value: a typo in a
 * string would put an audit record on order-events, where internal-identity is
 * not listening and nothing would report the loss.
 *
 * Stored by name, so the database still holds "ORDER" exactly as before and no
 * migration was needed.
 */
public enum OutboxAggregate {

    /** An order and its lifecycle events — OrderCreated and the rest. */
    ORDER,

    /**
     * An administrative action worth recording. Consumed by
     * internal-identity-service, which owns audit_logs.
     */
    AUDIT
}
