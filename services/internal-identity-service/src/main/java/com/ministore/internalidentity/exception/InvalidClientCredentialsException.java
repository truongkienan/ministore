package com.ministore.internalidentity.exception;

import com.ministore.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

/**
 * Client-credentials authentication failed. A BusinessException rather than
 * Spring Security's BadCredentialsException on purpose: the latter matches no
 * handler in GlobalExceptionHandler, so it would fall through to the
 * @ExceptionHandler(Exception.class) catch-all and be reported as 500 — and
 * logged at ERROR with a stack trace, making a routine wrong secret look like a
 * crash. The same trap the handler's AccessDeniedException note describes.
 *
 * INVALID_CLIENT is RFC 6749's invalid_client, which that spec also answers
 * with 401 for exactly this case.
 */
public class InvalidClientCredentialsException extends BusinessException {

    public InvalidClientCredentialsException() {
        super(HttpStatus.UNAUTHORIZED, "INVALID_CLIENT", "Client authentication failed.");
    }
}
