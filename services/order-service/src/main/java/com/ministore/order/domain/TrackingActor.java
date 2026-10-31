package com.ministore.order.domain;

/**
 * Who moved an order, as a customer may see it — TASK-095.
 *
 * `order_status_history.changed_by` holds an internal user id, the literal
 * SYSTEM, or the literal CUSTOMER. A raw internal user id must never reach the
 * storefront: it would tell a customer which employee touched their order, which
 * is neither their business nor something the dashboard's authors agreed to
 * publish.
 *
 * So the stored value is coarsened to one of three. The distinction a customer
 * genuinely needs is kept — seeing CANCELLED, they want to know whether THEY
 * cancelled it or we did — while the identity is not.
 */
public enum TrackingActor {

    /** The saga, a consumer, or a scheduled sweep. Nobody pressed anything. */
    SYSTEM,

    /** The customer themselves, through the storefront. */
    CUSTOMER,

    /** An internal user, deliberately not saying which one. */
    STAFF;

    /**
     * Anything that is not the literal SYSTEM or CUSTOMER is treated as STAFF,
     * including null.
     *
     * A default of STAFF rather than SYSTEM is the safer direction: if a future
     * writer puts something unexpected in changed_by, calling it STAFF
     * attributes it to a person who may not exist, whereas calling it SYSTEM
     * would tell a customer "nobody did this" about a change somebody made.
     * Over-attributing to staff is a smaller lie than denying human
     * involvement.
     */
    public static TrackingActor from(String changedBy) {
        if (CUSTOMER.name().equals(changedBy)) {
            return CUSTOMER;
        }
        if (SYSTEM.name().equals(changedBy)) {
            return SYSTEM;
        }
        return STAFF;
    }
}
