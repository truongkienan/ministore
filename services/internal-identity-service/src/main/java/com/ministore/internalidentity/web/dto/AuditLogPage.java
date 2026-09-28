package com.ministore.internalidentity.web.dto;

import java.util.List;

/**
 * An explicit page shape rather than returning Spring's Page directly — that
 * serializes PageImpl's internals, whose JSON is documented as unstable across
 * versions and would silently change what the dashboard receives on an upgrade.
 */
public record AuditLogPage(
    List<AuditLogResponse> items,
    int page,
    int size,
    long totalItems,
    int totalPages
) {
}
