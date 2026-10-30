package com.ministore.order.web;

import com.ministore.common.exception.AuthenticationRequiredException;
import com.ministore.common.security.CurrentUser;
import com.ministore.order.service.OrderCreationService;
import com.ministore.order.web.dto.CheckoutRequest;
import com.ministore.order.web.dto.OrderResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Order creation, TASK-092.
 *
 * The body is CheckoutRequest, unchanged — the same address, payment method and
 * displayed prices the preview takes. Creating an order is the same decision as
 * previewing it, committed; a separate request type would be two names for one
 * shape and an invitation for them to drift.
 */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderCreationService orders;

    public OrderController(OrderCreationService orders) {
        this.orders = orders;
    }

    /**
     * 201 when an order was created, 200 when this key already produced one.
     *
     * Returning 201 for a duplicate would claim a resource was created when
     * none was. The body is identical either way — the original order — so a
     * client that ignores the status still behaves correctly, and one that reads
     * it learns whether its retry was the one that counted.
     */
    @PostMapping
    public ResponseEntity<OrderResponse> create(
        @RequestHeader("Idempotency-Key")
        @NotBlank(message = "Idempotency-Key is required")
        @Size(max = 64, message = "Idempotency-Key must be at most 64 characters")
        String idempotencyKey,

        @Valid @RequestBody CheckoutRequest request) {

        var result = orders.create(currentCustomerId(), idempotencyKey, request);

        return ResponseEntity
            .status(result.newlyCreated() ? HttpStatus.CREATED : HttpStatus.OK)
            .body(OrderResponse.from(result.order()));
    }

    private static UUID currentCustomerId() {
        return CurrentUser.id().orElseThrow(() ->
            new AuthenticationRequiredException("Sign in to place an order."));
    }
}
