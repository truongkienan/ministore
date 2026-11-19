package com.ministore.internalidentity.service;

import com.ministore.common.security.CurrentUser;
import com.ministore.internalidentity.domain.AuditLog;
import com.ministore.internalidentity.repository.AuditLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import com.ministore.internalidentity.web.dto.AuditLogPage;
import com.ministore.internalidentity.web.dto.AuditLogResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import com.ministore.internalidentity.domain.AuditLog;
import java.time.Instant;
@Service
public class AuditService {

    private final AuditLogRepository auditLogs;

    public AuditService(AuditLogRepository auditLogs) {
        this.auditLogs = auditLogs;
    }

    /** Actor taken from the current token. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String action, String resourceType, String resourceId,
                       Map<String, Object> beforeState, Map<String, Object> afterState) {
        write(CurrentUser.id().orElse(null),
            CurrentUser.claim("username").orElse(null),
            action, resourceType, resourceId, beforeState, afterState);
    }

    /**
     * Explicit actor, for events that happen before any token exists — a login
     * that succeeded, or one that failed against a username that may not even
     * correspond to an account, in which case actorId is null.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordByActor(UUID actorId, String actorUsername, String action,
                              String resourceType, String resourceId) {
        write(actorId, actorUsername, action, resourceType, resourceId, null, null);
    }

    private void write(UUID actorId, String actorUsername, String action,
                       String resourceType, String resourceId,
                       Map<String, Object> beforeState, Map<String, Object> afterState) {
        auditLogs.save(new AuditLog(
            actorId,
            actorUsername,
            action,
            resourceType,
            resourceId,
            beforeState,
            afterState,
            CurrentUser.ipAddress().orElse(null),
            CurrentUser.userAgent().orElse(null)));
    }

    /**
     * Null-tolerant, unlike Map.of — a field that was null is information worth
     * recording. LinkedHashMap so the stored JSON keeps a predictable key order.
     */
    public static Map<String, Object> state(Object... pairs) {
        if (pairs.length % 2 != 0) {
            throw new IllegalArgumentException("state() requires key/value pairs");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }

    private static final int MAX_PAGE_SIZE = 200;

    /**
     * Newest first, always. An audit log is read to answer "what just happened",
     * so the sort is not the caller's choice.
     */
    @Transactional(readOnly = true)
    public AuditLogPage search(String actorUsername, String action, String resourceType,
                               Instant from, Instant to,
                               int page, int size) {

        Instant effectiveFrom = from != null ? from : Instant.EPOCH;
        Instant effectiveTo = to != null ? to : Instant.now().plusSeconds(60);
        int effectiveSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        Page<AuditLog> found = auditLogs.search(
            effectiveFrom,
            effectiveTo,
            blankToNull(actorUsername),
            blankToNull(action),
            blankToNull(resourceType),
            PageRequest.of(Math.max(page, 0), effectiveSize,
                Sort.by(Sort.Direction.DESC, "createdAt")));

        return new AuditLogPage(
            found.getContent().stream().map(AuditLogResponse::from).toList(),
            found.getNumber(),
            found.getSize(),
            found.getTotalElements(),
            found.getTotalPages());
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value;
    }
}
