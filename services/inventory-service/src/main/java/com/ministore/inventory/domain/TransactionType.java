package com.ministore.inventory.domain;

/**
 * Matches ck_inventory_transactions_type exactly. An enum rather than a String so
 * a typo is a compile error here and a constraint violation there.
 */
public enum TransactionType {
    RECEIPT,
    RESERVE,
    RELEASE,
    SHIP,
    ADJUST
}
