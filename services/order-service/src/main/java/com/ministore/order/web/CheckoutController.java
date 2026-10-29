package com.ministore.order.web;

import com.ministore.common.exception.AuthenticationRequiredException;
import com.ministore.common.security.CurrentUser;
import com.ministore.order.service.CheckoutQuote;
import com.ministore.order.service.CheckoutValidationService;
import com.ministore.order.web.dto.CheckoutQuoteResponse;
import com.ministore.order.web.dto.CheckoutRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Checkout preparation, TASK-091.
 *
 * POST rather than GET even though nothing is persisted: the request carries a
 * body — the chosen address, the payment method, and the prices the client
 * displayed — which GET cannot express, and a price quote must never be cached.
 *
 * "preview" rather than "validate" in the path because the response is useful,
 * not just a verdict: it is the priced basket the customer confirms against.
 * TASK-092 will add POST /api/v1/orders, which calls the same service inside its
 * transaction and is the request that actually creates something.
 *
 * Falls to SecurityConfig's customer chain, so a token is already required by
 * the time this runs. Unlike cart-service there is no permitAll path here — a
 * guest cannot check out.
 */
@RestController
@RequestMapping("/api/v1/checkout")
public class CheckoutController {

    private final CheckoutValidationService checkout;

    public CheckoutController(CheckoutValidationService checkout) {
        this.checkout = checkout;
    }

    /**
     * 200, not 201. Nothing is created — the schema has no status for a quote,
     * and the cart is still authoritative until TASK-092's order commits.
     */
    @PostMapping("/preview")
    public ResponseEntity<CheckoutQuoteResponse> preview(@Valid @RequestBody CheckoutRequest request) {
        CheckoutQuote quote = checkout.validate(currentCustomerId(), request);
        return ResponseEntity.ok(CheckoutQuoteResponse.from(quote));
    }

    /**
     * The filter chain already requires authentication, so this should be
     * unreachable. It exists because the alternative to an explicit failure is
     * Optional.get() throwing NoSuchElementException, which reaches
     * GlobalExceptionHandler's Exception catch-all as a 500 — and a
     * configuration change that opened this path should produce a 401, not a
     * server error.
     */
    private static UUID currentCustomerId() {
        return CurrentUser.id().orElseThrow(() ->
            new AuthenticationRequiredException("Sign in to check out."));
    }
}
