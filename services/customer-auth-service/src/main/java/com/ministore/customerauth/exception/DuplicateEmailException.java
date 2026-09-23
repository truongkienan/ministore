package com.ministore.customerauth.exception;

import com.ministore.common.exception.ConflictException;

public class DuplicateEmailException extends ConflictException {

    public DuplicateEmailException() {
        super("EMAIL_ALREADY_EXISTS", "An account with that email address already exists.");
    }
}
