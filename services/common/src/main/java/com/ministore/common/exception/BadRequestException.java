package com.ministore.common.exception;

import org.springframework.http.HttpStatus;

/**
 * A request the caller could fix, failing a rule bean validation cannot express.
 * @Valid already covers field shape; this is for cross-field and cross-row rules
 * such as "that parent sits below this category".
 */
public class BadRequestException extends BusinessException {

    public BadRequestException(String code, String message) {
        super(HttpStatus.BAD_REQUEST, code, message);
    }
}
