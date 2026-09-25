package com.ministore.internalidentity.web.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public record UpdateUserRolesRequest(

    @NotNull(message = "Role ids are required")
    List<UUID> roleIds
) {
}
