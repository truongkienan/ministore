package com.ministore.internalidentity.web.dto;

import com.ministore.internalidentity.domain.Role;

import java.time.Instant;
import java.util.UUID;

public record RoleResponse(
    UUID id,
    String name,
    String description,
    boolean system,
    Instant createdAt,
    Instant updatedAt
) {

    public static RoleResponse from(Role role) {
        return new RoleResponse(
            role.getId(),
            role.getName(),
            role.getDescription(),
            role.isSystem(),
            role.getCreatedAt(),
            role.getUpdatedAt());
    }
}
