package com.ministore.internalidentity.exception;

import com.ministore.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class PasswordTooShortException extends BusinessException {

    public PasswordTooShortException(int minLength) {
        super(HttpStatus.BAD_REQUEST, "PASSWORD_TOO_SHORT",
            "Password must be at least " + minLength + " characters.");
    }
}
