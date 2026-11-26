package com.ministore.notification.domain;

/**
 * What happened, from the customer's point of view — TASK-112.
 *
 * THE RECORDED SCHEMA LEFT THIS OPEN. `database-design.md` writes the field as
 * {@code "ORDER_CONFIRMED | PAYMENT_FAILED | ORDER_SHIPPED | ..."} — three
 * examples and an ellipsis — so the set is resolved here, from TASK-113's
 * description, which names exactly the seven events it consumes: OrderCreated,
 * OrderConfirmed, OrderCancelled, PaymentSucceeded, PaymentFailed,
 * OrderShipped and OrderDelivered.
 *
 * AN ENUM RATHER THAN A STRING, for the reason `Gender` gives in
 * customer-service: a typo is a compile error here instead of a document nobody
 * can query. It costs something real in MongoDB, though, and the cost is worth
 * stating: there is no check constraint behind this. In PostgreSQL a bad value
 * is refused by the database; here the collection would accept any string and
 * the enum is the ONLY thing enforcing the set — "the shape is enforced by the
 * application", as `database-design.md` puts it. So an unknown value arrives as
 * a deserialization failure at read time, in whatever code is reading, rather
 * than as a write that was never allowed.
 *
 * THE NAMES ARE THE EVENT'S, NOT THE NOTIFICATION'S, deliberately. `ORDER_PAID`
 * would read better in a UI, but `PAYMENT_SUCCEEDED` is traceable back to the
 * event that produced it — and with `sourceEventId` stored beside it, a support
 * question of the form "why did this customer get this" is answerable from the
 * document alone.
 */
public enum NotificationType {

    ORDER_CREATED,
    ORDER_CONFIRMED,
    ORDER_CANCELLED,
    PAYMENT_SUCCEEDED,
    PAYMENT_FAILED,
    ORDER_SHIPPED,
    ORDER_DELIVERED
}
