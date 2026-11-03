package com.ministore.order.domain;

/**
 * WHY an order was cancelled, as a code on the wire — TASK-098.
 *
 * Deliberately NOT the same thing as order_status_history.reason, despite
 * kafka-events.md using the same word for both. That column holds
 * CUSTOMER-FACING PROSE which TASK-095 publishes verbatim on the tracking
 * timeline; this is a machine-readable code for consumers to branch on.
 *
 * Conflating them is how "PAYMENT_FAILED" ends up rendered to a customer as the
 * explanation for their order disappearing. The two travel together and never
 * substitute for one another.
 */
public enum CancellationReason {

    /** The customer cancelled it themselves, while the status still permitted. */
    CUSTOMER_REQUESTED,

    /** TASK-097's saga: inventory could not hold the stock. */
    INSUFFICIENT_STOCK,

    /**
     * Phase 10. Declared now because payment-service will publish the event that
     * causes it, and a consumer branching on this enum should already compile
     * against the value rather than meet an unknown string at runtime.
     */
    PAYMENT_FAILED,

    /** A staff cancellation through TASK-096's dashboard. */
    STAFF_DECISION
}
