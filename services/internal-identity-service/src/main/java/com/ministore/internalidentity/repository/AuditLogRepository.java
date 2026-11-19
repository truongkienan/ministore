package com.ministore.internalidentity.repository;

import com.ministore.internalidentity.domain.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

    /**
     * The date bounds are always supplied — the service defaults them — so no
     * temporal parameter is ever compared to NULL, which PostgreSQL can refuse
     * with "could not determine data type of parameter". Only the three string
     * filters are optional.
     *
     * resourceType is TASK-145's addition: the task asks for filters by
     * "actor, action, target, and date range" and the target was the one not
     * implemented. The column has always been there — AuditLog.resourceType is
     * NOT NULL and AuditLogResponse already exposed it — so only the WHERE
     * clause was missing.
     */
    @Query("""
        SELECT a FROM AuditLog a
        WHERE a.createdAt >= :from
          AND a.createdAt < :to
          AND (:actorUsername IS NULL OR a.actorUsername = :actorUsername)
          AND (:action IS NULL OR a.action = :action)
          AND (:resourceType IS NULL OR a.resourceType = :resourceType)
        """)
    Page<AuditLog> search(@Param("from") Instant from,
                          @Param("to") Instant to,
                          @Param("actorUsername") String actorUsername,
                          @Param("action") String action,
                          @Param("resourceType") String resourceType,
                          Pageable pageable);
}
