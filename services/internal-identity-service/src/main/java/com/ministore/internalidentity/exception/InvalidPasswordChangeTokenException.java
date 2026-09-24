package com.ministore.internalidentity.exception;

import com.ministore.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class InvalidPasswordChangeTokenException extends BusinessException {

    public InvalidPasswordChangeTokenException() {
        super(HttpStatus.UNAUTHORIZED, "INVALID_PASSWORD_CHANGE_TOKEN",
            "The password-change token is missing, invalid or expired. Sign in again.");
    }
}
