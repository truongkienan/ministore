package com.ministore.inventory.service;

/**
 * Why a reservation did or did not happen. ALREADY_APPLIED is not a failure —
 * a replayed OrderCreated must leave the caller in the same state as the first
 * delivery, which is what at-least-once delivery requires.
 */
public enum ReservationOutcome {
    APPLIED,
    ALREADY_APPLIED,
    INSUFFICIENT_STOCK,
    UNKNOWN_VARIANT
}
