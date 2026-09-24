package com.ministore.internalidentity.repository;

import com.ministore.internalidentity.domain.InternalUser;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InternalUserRepository extends JpaRepository<InternalUser, UUID> {

    Optional<InternalUser> findByUsername(String username);

    /** Flat role names for the roles claim. */
    @Query(value = """
        SELECT DISTINCT r.name
        FROM roles r
        JOIN internal_user_roles ur ON ur.role_id = r.id
        WHERE ur.internal_user_id = :userId
        ORDER BY r.name
        """, nativeQuery = true)
    List<String> findRoleNames(@Param("userId") UUID userId);

    /**
     * The effective-permissions query from database-design.md, flattened to
     * resource:action for the perms claim. Runs once at login, never per request.
     */
    @Query(value = """
        SELECT DISTINCT p.resource || ':' || p.action AS code
        FROM permissions p
        JOIN role_permissions rp ON rp.permission_id = p.id
        JOIN internal_user_roles ur ON ur.role_id = rp.role_id
        WHERE ur.internal_user_id = :userId
        ORDER BY code
        """, nativeQuery = true)
    List<String> findPermissionCodes(@Param("userId") UUID userId);
}
