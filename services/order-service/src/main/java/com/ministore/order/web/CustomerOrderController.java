package com.ministore.order.web;

import com.ministore.common.exception.AuthenticationRequiredException;
import com.ministore.common.security.CurrentUser;
import com.ministore.common.web.PageResponse;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.service.OrderCancellationService;
import com.ministore.order.service.OrderQueryService;
import com.ministore.order.web.dto.CancelOrderRequest;
import com.ministore.order.web.dto.OrderResponse;
import com.ministore.order.web.dto.OrderSummaryResponse;
import com.ministore.order.web.dto.OrderTrackingResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * A customer's own order history, TASK-094.
 *
 * Shares /api/v1/orders with OrderController's POST — creating an order and
 * listing your orders are the same resource, and splitting them across two
 * paths would mean the storefront learning two.
 *
 * Both endpoints fall to SecurityConfig's CUSTOMER chain, so a token is already
 * required by the time they run. Authorisation is by ownership against the token
 * subject, never by a role: a customer token carries no authorities at all,
 * which is why there is no @PreAuthorize here and why TASK-096's dashboard
 * endpoints live on the separate internal path.
 *
 * No @PathVariable customer id anywhere. The caller cannot name whose orders to
 * read, so there is no parameter to tamper with.
 */
@RestController
@RequestMapping("/api/v1/orders")
public class CustomerOrderController {

    private final OrderQueryService orders;
    private final OrderCancellationService cancellations;

    public CustomerOrderController(OrderQueryService orders,
                                   OrderCancellationService cancellations) {
        this.orders = orders;
        this.cancellations = cancellations;
    }

    /**
     * @param status optional; an unparseable value is a 400 from the enum
     *               converter rather than a silently ignored filter
     */
    @GetMapping
    public ResponseEntity<PageResponse<OrderSummaryResponse>> listMine(
        @RequestParam(required = false) OrderStatus status,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size) {

        return ResponseEntity.ok(
            orders.listMine(currentCustomerId(), status, page, size));
    }

    /**
     * 403 when the order is not the caller's, and also when it does not exist —
     * see OrderQueryService.findMine for why those must be indistinguishable.
     */
    @GetMapping("/{orderId}")
    public ResponseEntity<OrderResponse> detail(@PathVariable UUID orderId) {
        return ResponseEntity.ok(
            OrderResponse.from(orders.findMine(currentCustomerId(), orderId)));
    }

    /**
     * The tracking timeline, TASK-095.
     *
     * A sub-resource of the order rather than a top-level /tracking path,
     * because a timeline has no identity of its own — it is a view of one order,
     * and the ownership rule that guards the order guards this too.
     *
     * Same 403 as detail, for the same reason: an order that is not the
     * caller's and one that does not exist must be indistinguishable.
     */
    @GetMapping("/{orderId}/tracking")
    public ResponseEntity<OrderTrackingResponse> tracking(@PathVariable UUID orderId) {
        return ResponseEntity.ok(orders.trackingFor(currentCustomerId(), orderId));
    }

    /**
     * Cancels one of the caller's own orders, TASK-098.
     *
     * POST on a sub-resource rather than DELETE on the order. Cancellation is a
     * STATE CHANGE, not a deletion — the order remains, readable, in the
     * customer's history and on its tracking timeline, which is exactly what
     * they need after cancelling. DELETE would imply the record goes away, and
     * an order is a financial record that never does.
     *
     * The body is optional: a customer who gives no reason still gets to cancel,
     * and requiring one would produce a lot of orders cancelled because "x".
     *
     * 409 when the status does not permit it, carrying what IS permitted and
     * that support can still help. 403 when the order is not the caller's AND
     * when it does not exist, for the reason detail() gives.
     */
    @PostMapping("/{orderId}/cancel")
    public ResponseEntity<OrderResponse> cancel(
        @PathVariable UUID orderId,
        @Valid @RequestBody(required = false) CancelOrderRequest request) {

        return ResponseEntity.ok(OrderResponse.from(cancellations.cancelMine(
            currentCustomerId(), orderId, request == null ? null : request.reason())));
    }

    private static UUID currentCustomerId() {
        return CurrentUser.id().orElseThrow(() ->
            new AuthenticationRequiredException("Sign in to view your orders."));
    }
}
