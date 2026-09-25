package com.ministore.internalidentity.web.dto;

import com.ministore.internalidentity.domain.Permission;

import java.util.UUID;

public record PermissionResponse(
    UUID id,
    String resource,
    String action,
    String code,
    String description
) {

    public static PermissionResponse from(Permission permission) {
        return new PermissionResponse(
            permission.getId(),
            permission.getResource(),
            permission.getAction(),
            permission.code(),
            permission.getDescription());
    }
}
