package com.ministore.common.exception;

import org.springframework.http.HttpStatus;

/**
 * Base for all expected, business-level failures. Anything extending this is a
 * known outcome the handler turns into a clean response — not a bug.
 */
public abstract class BusinessException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    protected BusinessException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}