package com.ministore.internalidentity.repository;

import com.ministore.internalidentity.domain.Permission;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface PermissionRepository extends JpaRepository<Permission, UUID> {

    @Query(value = """
        SELECT p.* FROM permissions p
        JOIN role_permissions rp ON rp.permission_id = p.id
        WHERE rp.role_id = :roleId
        ORDER BY p.resource, p.action
        """, nativeQuery = true)
    List<Permission> findByRoleId(@Param("roleId") UUID roleId);
}
