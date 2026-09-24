package com.ministore.internalidentity.exception;

import com.ministore.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class PasswordUnchangedException extends BusinessException {

    public PasswordUnchangedException() {
        super(HttpStatus.BAD_REQUEST, "PASSWORD_UNCHANGED",
            "The new password must differ from the current one.");
    }
}
