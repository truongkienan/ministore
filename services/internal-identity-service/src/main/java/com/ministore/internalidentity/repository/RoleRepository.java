package com.ministore.internalidentity.repository;

import com.ministore.internalidentity.domain.Role;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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
}
