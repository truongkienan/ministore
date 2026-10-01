package com.ministore.customerauth.exception;

import com.ministore.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

/**
 * Mirrors internal-identity's exception of the same name, deliberately separate:
 * the two account domains set their own minimums and neither should be able to
 * weaken the other.
 */
public class PasswordTooShortException extends BusinessException {

    public PasswordTooShortException(int minLength) {
        super(HttpStatus.BAD_REQUEST, "PASSWORD_TOO_SHORT",
            "Password must be at least " + minLength + " characters.");
    }
}
