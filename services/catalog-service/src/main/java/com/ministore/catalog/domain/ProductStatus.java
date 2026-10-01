package com.ministore.catalog.domain;

/**
 * Matches ck_products_status exactly. An enum rather than a String so a typo is a
 * compile error here and a constraint violation there — two independent guards on
 * the same three values.
 */
public enum ProductStatus {
    DRAFT,
    ACTIVE,
    ARCHIVED
}
