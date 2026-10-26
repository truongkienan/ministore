package com.ministore.cart.exception;

import com.ministore.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

/**
 * No customer token on a cart call.
 *
 * Thrown by the service rather than enforced by SecurityConfig, because
 * `/api/v1/cart/**` is deliberately permitAll — guest carts (TASK-086) must work
 * before any login exists, so Spring cannot reject an anonymous request here.
 * Until TASK-086 lands, a cart call without a customer is an error.
 *
 * A BusinessException so GlobalExceptionHandler renders it with a code. Spring
 * Security's own AuthenticationException would fall through to the Exception
 * catch-all as a 500 — the trap TASK-197 Stage 1 hit.
 */
public class AuthenticationRequiredException extends BusinessException {

    public AuthenticationRequiredException() {
        super(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED",
            "Sign in to use your cart.");
    }
}
