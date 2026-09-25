package com.ministore.internalidentity.repository;

import com.ministore.internalidentity.domain.InternalUser;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Modifying;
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

    boolean existsByUsername(String username);

    /**
     * CAST(... AS citext) is mandatory, not decoration. JDBC sends a String as
     * varchar, and the only implicit cast citext defines runs citext -> varchar,
     * so PostgreSQL would compare varchar to varchar — case-sensitively — and the
     * column type would do nothing. See Change Log v3.3.
     */
    @Query(value = "SELECT count(*) > 0 FROM internal_users WHERE email = CAST(:email AS citext)",
        nativeQuery = true)
    boolean existsByEmail(@Param("email") String email);

    @Modifying
    @Query(value = "DELETE FROM internal_user_roles WHERE internal_user_id = :userId",
        nativeQuery = true)
    int clearRoles(@Param("userId") UUID userId);

    @Modifying
    @Query(value = """
        INSERT INTO internal_user_roles (internal_user_id, role_id, granted_by)
        VALUES (:userId, :roleId, :grantedBy)
        """, nativeQuery = true)
    void grantRole(@Param("userId") UUID userId,
                   @Param("roleId") UUID roleId,
                   @Param("grantedBy") UUID grantedBy);
}
