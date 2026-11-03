package com.ministore.order.domain;

/**
 * The checkout saga's steps, matching ck_order_saga_steps_step exactly.
 *
 * The seven steps of docs/distributed-transactions.md, minus STOCK_CHECK: step 1
 * is a gRPC call made BEFORE the order exists, so there is no order_id to record
 * it against, and its failure returns 409 with no order created.
 *
 * Three of these are declared and WRITTEN BY NOTHING YET, deliberately — see
 * V5's comment. PAYMENT_RECORD and PAYMENT_CAPTURE belong to payment-service and
 * NOTIFY to notification-service, neither of which exists before Phase 10.
 * Naming them now costs nothing; omitting them would cost a migration whose only
 * purpose was widening a CHECK, which is the mistake ck_orders_status made.
 */
public enum SagaStep {

    /** Step 3. inventory-service holds the stock; one row PER VARIANT. */
    STOCK_RESERVE,

    /** Step 4, Phase 10. payment-service inserts the payments row. */
    PAYMENT_RECORD,

    /** Step 5, Phase 10. The only step with a real compensation. */
    PAYMENT_CAPTURE,

    /** Step 6. This service moves the order to CONFIRMED. */
    ORDER_CONFIRM,

    /** Step 7, Phase 11. A failed send never invalidates a paid order. */
    NOTIFY
}
