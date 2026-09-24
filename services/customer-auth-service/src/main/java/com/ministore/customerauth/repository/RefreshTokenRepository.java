package com.ministore.customerauth.repository;

import com.ministore.customerauth.domain.RefreshToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /** Used when reuse is detected: every live token for the customer is killed. */
    @Modifying
    @Query("UPDATE RefreshToken t SET t.revokedAt = :now, t.updatedAt = :now "
        + "WHERE t.customerId = :customerId AND t.revokedAt IS NULL")
    int revokeAllForCustomer(@Param("customerId") UUID customerId, @Param("now") Instant now);
}
