package com.ministore.customerauth.domain;

/**
 * Mirrors the ck_customer_credentials_status CHECK constraint.
 * Changing these values requires a migration.
 */
public enum CustomerStatus {
    ACTIVE,
    LOCKED,
    DISABLED
}
