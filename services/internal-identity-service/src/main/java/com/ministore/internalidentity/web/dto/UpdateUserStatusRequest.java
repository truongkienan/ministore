package com.ministore.internalidentity.web.dto;

import com.ministore.internalidentity.domain.InternalUserStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateUserStatusRequest(

    @NotNull(message = "Status is required")
    InternalUserStatus status
) {
}
