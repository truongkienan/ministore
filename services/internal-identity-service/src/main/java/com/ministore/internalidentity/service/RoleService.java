package com.ministore.internalidentity.service;

import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.internalidentity.domain.Role;
import com.ministore.internalidentity.domain.Permission;
import com.ministore.internalidentity.repository.RoleRepository;
import com.ministore.internalidentity.web.dto.CreateRoleRequest;
import com.ministore.internalidentity.web.dto.RoleResponse;
import com.ministore.internalidentity.web.dto.UpdateRoleRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ministore.internalidentity.repository.PermissionRepository;
import com.ministore.internalidentity.web.dto.PermissionResponse;
import com.ministore.internalidentity.web.dto.UpdateRolePermissionsRequest;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.UUID;

@Service
public class RoleService {

    private static final Logger log = LoggerFactory.getLogger(RoleService.class);

    private final RoleRepository roles;
    private final PermissionRepository permissions;
    private final AuditService auditService;

    public RoleService(RoleRepository roles,
                       PermissionRepository permissions,
                       AuditService auditService) {
        this.roles = roles;
        this.permissions = permissions;
        this.auditService = auditService;
    }

    @Transactional
    public RoleResponse create(CreateRoleRequest request) {
        if (roles.existsByName(request.name())) {
            throw new ConflictException("ROLE_NAME_TAKEN",
                "A role named " + request.name() + " already exists.");
        }

        Role role = roles.save(new Role(request.name(), request.description()));

        auditService.record("ROLE_CREATED", "Role", role.getId().toString(),
            null,
            AuditService.state("name", role.getName(), "description", role.getDescription()));

        log.info("Role {} created as {}", request.name(), role.getId());
        return RoleResponse.from(role);
    }

    @Transactional(readOnly = true)
    public List<RoleResponse> list() {
        return roles.findAll(Sort.by("name")).stream()
            .map(RoleResponse::from)
            .toList();
    }

    @Transactional(readOnly = true)
    public RoleResponse get(UUID id) {
        return RoleResponse.from(find(id));
    }

    @Transactional
    public RoleResponse update(UUID id, UpdateRoleRequest request) {
        Role role = find(id);
        boolean renaming = !role.getName().equals(request.name());

        if (renaming && role.isSystem()) {
            // BootstrapAdminRunner looks ADMIN up by name; so will TASK-046's checks.
            throw new ConflictException("SYSTEM_ROLE_IMMUTABLE",
                "A system role cannot be renamed.");
        }

        if (renaming && roles.existsByName(request.name())) {
            throw new ConflictException("ROLE_NAME_TAKEN",
                "A role named " + request.name() + " already exists.");
        }

        Map<String, Object> before =
            AuditService.state("name", role.getName(), "description", role.getDescription());

        role.rename(request.name());
        role.describe(request.description());

        auditService.record("ROLE_UPDATED", "Role", id.toString(),
            before,
            AuditService.state("name", role.getName(), "description", role.getDescription()));

        log.info("Role {} updated", id);
        return RoleResponse.from(role);
    }

    @Transactional
    public void delete(UUID id) {
        Role role = find(id);

        if (role.isSystem()) {
            throw new ConflictException("SYSTEM_ROLE_IMMUTABLE",
                "A system role cannot be deleted.");
        }

        long assigned = roles.countAssignments(id);
        if (assigned > 0) {
            throw new ConflictException("ROLE_IN_USE",
                assigned + " account(s) still hold this role.");
        }

        // Captured before the delete — afterwards there is nothing left to read.
        Map<String, Object> before = AuditService.state(
            "name", role.getName(),
            "description", role.getDescription(),
            "system", role.isSystem());

        auditService.record("ROLE_DELETED", "Role", id.toString(), before, null);

        roles.delete(role);
        log.info("Role {} deleted", id);
    }

    @Transactional(readOnly = true)
    public List<PermissionResponse> listPermissions(UUID roleId) {
        find(roleId);
        return permissions.findByRoleId(roleId).stream()
            .map(PermissionResponse::from)
            .toList();
    }

    /**
     * Replaces the role's permission set wholesale — PUT semantics.
     *
     * System roles are refused for the same reason they cannot be renamed: they
     * are defined by migration, and stripping role:update from ADMIN would leave
     * nobody able to put it back.
     */
    @Transactional
    public List<PermissionResponse> setPermissions(UUID roleId,
                                                   UpdateRolePermissionsRequest request,
                                                   UUID grantedBy) {
        Role role = find(roleId);

        if (role.isSystem()) {
            throw new ConflictException("SYSTEM_ROLE_IMMUTABLE",
                "A system role's permissions cannot be changed.");
        }

        Set<UUID> requested = new LinkedHashSet<>(request.permissionIds());

        if (!requested.isEmpty()) {
            List<UUID> existing = roles.findExistingPermissionIds(List.copyOf(requested));
            if (existing.size() != requested.size()) {
                Set<UUID> missing = new LinkedHashSet<>(requested);
                missing.removeAll(existing);
                throw new ResourceNotFoundException("Permission", missing);
            }
        }

        List<String> beforeCodes = permissions.findByRoleId(roleId).stream()
            .map(Permission::code)
            .toList();

        roles.clearPermissions(roleId);
        requested.forEach(id -> roles.grantPermission(roleId, id, grantedBy));

        List<PermissionResponse> after = permissions.findByRoleId(roleId).stream()
            .map(PermissionResponse::from)
            .toList();

        auditService.record("ROLE_PERMISSIONS_REPLACED", "Role", roleId.toString(),
            AuditService.state("permissions", beforeCodes),
            AuditService.state("permissions", after.stream().map(PermissionResponse::code).toList()));

        log.info("Role {} permissions replaced with {} grant(s) by {}",
            roleId, requested.size(), grantedBy);

        return after;
    }

    private Role find(UUID id) {
        return roles.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Role", id));
    }
}
