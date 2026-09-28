package com.ministore.internalidentity.service;

import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.internalidentity.config.AuthProperties;
import com.ministore.internalidentity.domain.InternalUser;
import com.ministore.internalidentity.domain.InternalUserStatus;
import com.ministore.internalidentity.exception.PasswordTooShortException;
import com.ministore.internalidentity.repository.InternalRefreshTokenRepository;
import com.ministore.internalidentity.repository.InternalUserRepository;
import com.ministore.internalidentity.web.dto.CreateInternalUserRequest;
import com.ministore.internalidentity.web.dto.InternalUserResponse;
import com.ministore.internalidentity.web.dto.UpdateInternalUserRequest;
import com.ministore.internalidentity.web.dto.UpdateUserStatusRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ministore.internalidentity.repository.RoleRepository;
import com.ministore.internalidentity.web.dto.RoleResponse;
import com.ministore.internalidentity.web.dto.UpdateUserRolesRequest;
import java.util.LinkedHashSet;
import java.util.Set;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.ministore.internalidentity.domain.Role;
import java.util.Map;
@Service
public class InternalUserService {

    private static final Logger log = LoggerFactory.getLogger(InternalUserService.class);

    private final InternalUserRepository users;
    private final RoleRepository roles;
    private final InternalRefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;
    private final AuditService auditService;

    public InternalUserService(InternalUserRepository users,
                               RoleRepository roles,
                               InternalRefreshTokenRepository refreshTokens,
                               PasswordEncoder passwordEncoder,
                               AuthProperties properties,
                               AuditService auditService) {
        this.users = users;
        this.roles = roles;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.auditService = auditService;
    }

    @Transactional
    public InternalUserResponse create(CreateInternalUserRequest request) {
        if (request.password().length() < properties.passwordMinLength()) {
            throw new PasswordTooShortException(properties.passwordMinLength());
        }
        if (users.existsByUsername(request.username())) {
            throw new ConflictException("USERNAME_TAKEN",
                "An account with username " + request.username() + " already exists.");
        }
        if (users.existsByEmail(request.email())) {
            throw new ConflictException("EMAIL_TAKEN",
                "An account with that email already exists.");
        }

        InternalUser user = users.save(new InternalUser(
            request.username(),
            request.email(),
            passwordEncoder.encode(request.password()),
            request.fullName()));

        // No password material, hashed or otherwise, ever enters an audit record.
        auditService.record("ACCOUNT_CREATED", "InternalUser", user.getId().toString(),
            null,
            AuditService.state(
                "username", user.getUsername(),
                "email", user.getEmail(),
                "fullName", user.getFullName(),
                "status", user.getStatus().name()));

        log.info("Internal account {} created as {}", request.username(), user.getId());
        return InternalUserResponse.from(user);
    }


    @Transactional(readOnly = true)
    public List<InternalUserResponse> list() {
        return users.findAll(Sort.by("username")).stream()
            .map(InternalUserResponse::from)
            .toList();
    }

    @Transactional(readOnly = true)
    public InternalUserResponse get(UUID id) {
        return InternalUserResponse.from(find(id));
    }

    @Transactional
    public InternalUserResponse update(UUID id, UpdateInternalUserRequest request) {
        InternalUser user = find(id);

        if (!user.getEmail().equalsIgnoreCase(request.email())
            && users.existsByEmail(request.email())) {
            throw new ConflictException("EMAIL_TAKEN",
                "An account with that email already exists.");
        }

        Map<String, Object> before =
            AuditService.state("email", user.getEmail(), "fullName", user.getFullName());

        user.updateProfile(request.email(), request.fullName());

        auditService.record("ACCOUNT_UPDATED", "InternalUser", id.toString(),
            before,
            AuditService.state("email", user.getEmail(), "fullName", user.getFullName()));

        log.info("Internal account {} updated", id);
        return InternalUserResponse.from(user);
    }

    /**
     * Anything other than ACTIVE ends the account's sessions immediately —
     * otherwise a suspended employee keeps working for up to twelve hours on the
     * refresh token they already hold.
     */
    @Transactional
    public InternalUserResponse changeStatus(UUID id, UpdateUserStatusRequest request, UUID actor) {
        InternalUser user = find(id);

        if (id.equals(actor) && request.status() != InternalUserStatus.ACTIVE) {
            throw new ConflictException("CANNOT_DISABLE_SELF",
                "You cannot suspend or disable your own account.");
        }

        Map<String, Object> before = AuditService.state("status", user.getStatus().name());

        user.changeStatus(request.status());

        int revoked = 0;
        if (request.status() != InternalUserStatus.ACTIVE) {
            revoked = refreshTokens.revokeAllForUser(id, Instant.now());
            log.info("Internal account {} set to {} by {}; {} session(s) revoked",
                id, request.status(), actor, revoked);
        } else {
            log.info("Internal account {} set to ACTIVE by {}", id, actor);
        }

        auditService.record("ACCOUNT_STATUS_CHANGED", "InternalUser", id.toString(),
            before,
            AuditService.state(
                "status", user.getStatus().name(),
                "sessionsRevoked", revoked));

        return InternalUserResponse.from(user);
    }

    @Transactional(readOnly = true)
    public List<RoleResponse> listRoles(UUID userId) {
        find(userId);
        return roles.findByUserId(userId).stream()
            .map(RoleResponse::from)
            .toList();
    }

    /**
     * Replaces the account's roles wholesale — PUT semantics.
     *
     * Takes effect on the holder's next token refresh, so at most one access-token
     * lifetime (15 minutes) later. InternalTokenRefreshService re-resolves perms on
     * every refresh rather than copying them forward. Immediate revocation would
     * need a jti denylist in Redis, which authentication.md deliberately rejects as
     * the default because it puts a Redis read in front of every request.
     */
    @Transactional
    public List<RoleResponse> setRoles(UUID userId, UpdateUserRolesRequest request, UUID actor) {
        InternalUser user = find(userId);

        if (userId.equals(actor)) {
            throw new ConflictException("CANNOT_CHANGE_OWN_ROLES",
                "You cannot change your own roles.");
        }

        Set<UUID> requested = new LinkedHashSet<>(request.roleIds());

        if (!requested.isEmpty()) {
            List<UUID> existing = roles.findExistingRoleIds(List.copyOf(requested));
            if (existing.size() != requested.size()) {
                Set<UUID> missing = new LinkedHashSet<>(requested);
                missing.removeAll(existing);
                throw new ResourceNotFoundException("Role", missing);
            }
        }

        List<String> beforeRoles = roles.findByUserId(userId).stream()
            .map(Role::getName)
            .toList();

        users.clearRoles(userId);
        requested.forEach(roleId -> users.grantRole(userId, roleId, actor));

        List<RoleResponse> after = roles.findByUserId(userId).stream()
            .map(RoleResponse::from)
            .toList();

        auditService.record("ACCOUNT_ROLES_REPLACED", "InternalUser", userId.toString(),
            AuditService.state("roles", beforeRoles),
            AuditService.state("roles", after.stream().map(RoleResponse::name).toList()));

        log.info("Account {} roles replaced with {} role(s) by {}",
            user.getId(), requested.size(), actor);

        return after;
    }

    private InternalUser find(UUID id) {
        return users.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Internal account", id));
    }
}
