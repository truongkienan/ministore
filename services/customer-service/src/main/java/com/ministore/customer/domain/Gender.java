package com.ministore.customer.domain;

/**
 * Matches ck_customers_gender exactly. An enum rather than a String so a typo
 * is a compile error here and a constraint violation there.
 */
public enum Gender {
    MALE,
    FEMALE,
    OTHER
}
