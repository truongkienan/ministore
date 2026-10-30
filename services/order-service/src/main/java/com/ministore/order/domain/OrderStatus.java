package com.ministore.order.domain;

/**
 * The eight statuses, matching orders.status's ck_orders_status CHECK exactly.
 *
 * EIGHT, not the six database-design.md's table listed — Change Log v9.1.
 * TASK-093's state machine names PROCESSING and REFUNDED, so constraining to six
 * would have meant a later migration whose only purpose was widening a
 * constraint that should have been right.
 *
 * TASK-092 only ever writes PENDING. The transitions between these are TASK-093's
 * work, and this enum deliberately declares no `canTransitionTo` yet: a state
 * machine spread between an enum and a service is a state machine nobody can
 * read in one place.
 */
public enum OrderStatus {

    /** Created, nothing reserved or paid yet. The only status TASK-092 writes. */
    PENDING,

    /** Stock reserved. TASK-097's saga advances to here on InventoryReserved. */
    CONFIRMED,

    PAID,
    PROCESSING,
    SHIPPED,
    DELIVERED,
    CANCELLED,
    REFUNDED
}
