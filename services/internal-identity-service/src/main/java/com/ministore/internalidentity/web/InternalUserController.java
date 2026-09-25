package com.ministore.internalidentity.web;

import com.ministore.internalidentity.service.InternalUserService;
import com.ministore.internalidentity.web.dto.CreateInternalUserRequest;
import com.ministore.internalidentity.web.dto.InternalUserResponse;
import com.ministore.internalidentity.web.dto.UpdateInternalUserRequest;
import com.ministore.internalidentity.web.dto.UpdateUserStatusRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.ministore.internalidentity.web.dto.RoleResponse;
import com.ministore.internalidentity.web.dto.UpdateUserRolesRequest;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/internal/users")
public class InternalUserController {

    private final InternalUserService userService;

    public InternalUserController(InternalUserService userService) {
        this.userService = userService;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('user:create')")
    public ResponseEntity<InternalUserResponse> create(
        @Valid @RequestBody CreateInternalUserRequest request) {

        return ResponseEntity.status(HttpStatus.CREATED).body(userService.create(request));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('user:read')")
    public ResponseEntity<List<InternalUserResponse>> list() {
        return ResponseEntity.ok(userService.list());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('user:read')")
    public ResponseEntity<InternalUserResponse> get(@PathVariable UUID id) {
        return ResponseEntity.ok(userService.get(id));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('user:update')")
    public ResponseEntity<InternalUserResponse> update(
        @PathVariable UUID id,
        @Valid @RequestBody UpdateInternalUserRequest request) {

        return ResponseEntity.ok(userService.update(id, request));
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAuthority('user:update')")
    public ResponseEntity<InternalUserResponse> changeStatus(
        @PathVariable UUID id,
        @Valid @RequestBody UpdateUserStatusRequest request,
        @AuthenticationPrincipal Jwt jwt) {

        UUID actor = UUID.fromString(jwt.getSubject());
        return ResponseEntity.ok(userService.changeStatus(id, request, actor));
    }
    @GetMapping("/{id}/roles")
    @PreAuthorize("hasAuthority('user:read')")
    public ResponseEntity<List<RoleResponse>> listRoles(@PathVariable UUID id) {
        return ResponseEntity.ok(userService.listRoles(id));
    }

    @PutMapping("/{id}/roles")
    @PreAuthorize("hasAuthority('user:update')")
    public ResponseEntity<List<RoleResponse>> setRoles(
        @PathVariable UUID id,
        @Valid @RequestBody UpdateUserRolesRequest request,
        @AuthenticationPrincipal Jwt jwt) {

        UUID actor = UUID.fromString(jwt.getSubject());
        return ResponseEntity.ok(userService.setRoles(id, request, actor));
    }
}
