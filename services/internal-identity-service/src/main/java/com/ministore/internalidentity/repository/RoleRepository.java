package com.ministore.internalidentity.repository;

import com.ministore.internalidentity.domain.Role;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Modifying;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RoleRepository extends JpaRepository<Role, UUID> {

    Optional<Role> findByName(String name);

    boolean existsByName(String name);

    /**
     * internal_user_roles has no entity, so this counts natively. Checked before
     * delete to turn the ON DELETE RESTRICT into a 409 rather than a 500.
     */
    @Query(value = "SELECT count(*) FROM internal_user_roles WHERE role_id = :roleId",
        nativeQuery = true)
    long countAssignments(@Param("roleId") UUID roleId);
    @Modifying
    @Query(value = "DELETE FROM role_permissions WHERE role_id = :roleId", nativeQuery = true)
    int clearPermissions(@Param("roleId") UUID roleId);

    @Modifying
    @Query(value = """
        INSERT INTO role_permissions (role_id, permission_id, granted_by)
        VALUES (:roleId, :permissionId, :grantedBy)
        """, nativeQuery = true)
    void grantPermission(@Param("roleId") UUID roleId,
                         @Param("permissionId") UUID permissionId,
                         @Param("grantedBy") UUID grantedBy);

    @Query(value = "SELECT id FROM permissions WHERE id IN (:ids)", nativeQuery = true)
    List<UUID> findExistingPermissionIds(@Param("ids") List<UUID> ids);

    @Query(value = """
        SELECT r.* FROM roles r
        JOIN internal_user_roles ur ON ur.role_id = r.id
        WHERE ur.internal_user_id = :userId
        ORDER BY r.name
        """, nativeQuery = true)
    List<Role> findByUserId(@Param("userId") UUID userId);

    @Query(value = "SELECT id FROM roles WHERE id IN (:ids)", nativeQuery = true)
    List<UUID> findExistingRoleIds(@Param("ids") List<UUID> ids);
}
