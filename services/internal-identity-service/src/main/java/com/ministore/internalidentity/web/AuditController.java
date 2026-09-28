package com.ministore.internalidentity.web;

import com.ministore.internalidentity.service.AuditService;
import com.ministore.internalidentity.web.dto.AuditLogPage;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/internal/audit-logs")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    /**
     * Read-only by design. There is no POST, PUT or DELETE here — records are
     * written only as a side effect of the action they describe, and an audit
     * trail an administrator can edit is not an audit trail.
     */
    @GetMapping
    @PreAuthorize("hasAuthority('audit:read')")
    public ResponseEntity<AuditLogPage> search(
        @RequestParam(required = false) String actor,
        @RequestParam(required = false) String action,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "50") int size) {

        return ResponseEntity.ok(auditService.search(actor, action, from, to, page, size));
    }
}
