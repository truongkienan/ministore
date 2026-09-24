package com.ministore.internalidentity.exception;

import com.ministore.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class InvalidRefreshTokenException extends BusinessException {

    public InvalidRefreshTokenException() {
        super(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN",
            "The refresh token is invalid, expired or already used. Sign in again.");
    }
}
