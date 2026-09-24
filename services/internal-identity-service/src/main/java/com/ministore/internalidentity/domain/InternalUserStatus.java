package com.ministore.internalidentity.domain;

/**
 * Mirrors the ck_internal_users_status CHECK constraint.
 * Changing these values requires a migration.
 */
public enum InternalUserStatus {
    ACTIVE,
    SUSPENDED,
    DISABLED
}
