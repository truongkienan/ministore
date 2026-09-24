package com.ministore.internalidentity.repository;

import com.ministore.internalidentity.domain.InternalRefreshToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface InternalRefreshTokenRepository extends JpaRepository<InternalRefreshToken, UUID> {

    Optional<InternalRefreshToken> findByTokenHash(String tokenHash);

    /** Used when reuse is detected: every live token for the employee is killed. */
    @Modifying
    @Query("UPDATE InternalRefreshToken t SET t.revokedAt = :now, t.updatedAt = :now "
        + "WHERE t.internalUserId = :userId AND t.revokedAt IS NULL")
    int revokeAllForUser(@Param("userId") UUID userId, @Param("now") Instant now);
}
