package com.ministore.common.exception;

import org.springframework.http.HttpStatus;

/**
 * The caller must be signed in, and is not.
 *
 * A BusinessException so GlobalExceptionHandler renders it with a code. Spring
 * Security's own AuthenticationException would fall through to the Exception
 * catch-all as a 500 — the trap TASK-197 Stage 1 hit with BadCredentialsException.
 *
 * Needed where a path is deliberately permitAll and the SERVICE, not the filter
 * chain, decides authentication is required. cart-service has that shape because
 * guest carts must work before any login exists; order-service has it because it
 * refuses to call an upstream anonymously, where an anonymous /api/v1/cart call
 * would quietly succeed and return a different, empty cart.
 *
 * Moved here from cart-service by TASK-091, its second consumer, under the same
 * extract-at-two rule as TASK-199's protos and TASK-200's token client. Takes a
 * message rather than hard-coding one: cart says "Sign in to use your cart", and
 * a shared class should not put the word "cart" in an order-service response.
 */
public class AuthenticationRequiredException extends BusinessException {

    public AuthenticationRequiredException(String message) {
        super(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", message);
    }
}
