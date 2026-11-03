package com.ministore.order.domain;

/**
 * Whether a saga step worked, matching ck_order_saga_steps_outcome exactly.
 *
 * Two values and no PENDING, which is a deliberate omission. A step row is
 * written when its outcome is KNOWN — on consuming the event that reports it —
 * so there is no moment at which a row exists without one. A PENDING value would
 * invite a second write to update it, and this table is append-only: the saga
 * records what happened, it does not maintain a status.
 */
public enum SagaOutcome {

    SUCCEEDED,

    FAILED
}
