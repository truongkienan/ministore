package com.ministore.internalidentity.web.dto;

import com.ministore.internalidentity.domain.InternalUser;
import com.ministore.internalidentity.domain.InternalUserStatus;

import java.time.Instant;
import java.util.UUID;

public record InternalUserResponse(
    UUID id,
    String username,
    String email,
    String fullName,
    InternalUserStatus status,
    boolean mustChangePassword,
    Instant lockedUntil,
    Instant lastLoginAt,
    Instant createdAt,
    Instant updatedAt
) {

    public static InternalUserResponse from(InternalUser user) {
        return new InternalUserResponse(
            user.getId(),
            user.getUsername(),
            user.getEmail(),
            user.getFullName(),
            user.getStatus(),
            user.isMustChangePassword(),
            user.getLockedUntil(),
            user.getLastLoginAt(),
            user.getCreatedAt(),
            user.getUpdatedAt());
    }
}
