package com.ministore.common.exception;

import org.springframework.http.HttpStatus;

/**
 * The caller is authenticated but not permitted to do this.
 *
 * Distinct from Spring Security's AccessDeniedException, which
 * GlobalExceptionHandler already maps to 403 — but always with the single code
 * ACCESS_DENIED. This one carries a code, so a client can tell "that address is
 * not yours" from "you lack the order:write permission" without parsing prose.
 * TASK-091 asks for clear error codes for three distinct rejections; one shared
 * code cannot provide them.
 *
 * Added by TASK-091 and expected to serve TASK-096's permission checks too.
 *
 * Reach for AccessDeniedException when a @PreAuthorize check refuses the call —
 * Spring throws it and the generic code is honest there. Reach for this when
 * your own code decides the caller may not proceed and the reason is worth
 * naming.
 */
public class ForbiddenException extends BusinessException {

    public ForbiddenException(String code, String message) {
        super(HttpStatus.FORBIDDEN, code, message);
    }
}
