package com.ministore.cart.exception;

import com.ministore.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

/**
 * A dependency this request needed could not be reached.
 *
 * 503 and not 500: nothing is wrong with this service or with the request, and
 * the distinction is what tells a client the call is worth retrying. A
 * BusinessException subclass so GlobalExceptionHandler renders it with a code
 * instead of letting it reach the Exception catch-all — the trap TASK-197 Stage 1
 * hit with BadCredentialsException.
 *
 * The message deliberately names no host and no upstream service. It reaches the
 * shopper, and the internal topology is not theirs to learn.
 */
public class UpstreamUnavailableException extends BusinessException {

    public UpstreamUnavailableException(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "UPSTREAM_UNAVAILABLE", message);
    }
}
