package com.ministore.internalidentity.web.dto;

import com.ministore.internalidentity.domain.AuditLog;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record AuditLogResponse(
    UUID id,
    UUID actorId,
    String actorUsername,
    String action,
    String resourceType,
    String resourceId,
    Map<String, Object> beforeState,
    Map<String, Object> afterState,
    String ipAddress,
    String userAgent,
    Instant createdAt
) {

    public static AuditLogResponse from(AuditLog log) {
        return new AuditLogResponse(
            log.getId(),
            log.getActorId(),
            log.getActorUsername(),
            log.getAction(),
            log.getResourceType(),
            log.getResourceId(),
            log.getBeforeState(),
            log.getAfterState(),
            log.getIpAddress(),
            log.getUserAgent(),
            log.getCreatedAt());
    }
}
