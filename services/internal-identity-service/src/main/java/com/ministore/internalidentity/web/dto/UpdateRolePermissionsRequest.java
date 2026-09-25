package com.ministore.internalidentity.web.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public record UpdateRolePermissionsRequest(

    @NotNull(message = "Permission ids are required")
    List<UUID> permissionIds
) {
}
