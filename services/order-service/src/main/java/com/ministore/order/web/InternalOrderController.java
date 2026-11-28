package com.ministore.order.web;

import com.ministore.common.web.PageResponse;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.service.InternalOrderService;
import com.ministore.order.web.dto.InternalOrderDetailResponse;
import com.ministore.order.web.dto.InternalOrderStatsResponse;
import com.ministore.order.web.dto.InternalOrderSummaryResponse;
import com.ministore.order.web.dto.OrderStatusChangeRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/**
 * The dashboard's order management, TASK-096.
 *
 * The first request order-service's INTERNAL filter chain has ever served. That
 * chain has existed since TASK-089 and matched this exact path, verifying
 * against the internal issuer's public key, with nothing behind it — so until
 * now "a customer token is rejected here" was true only in the sense that
 * everything was.
 *
 * @PreAuthorize rather than a path rule in SecurityConfig. The chain's job is
 * "which issuer signed this", and the method's job is "may this person do this";
 * keeping them apart means a new endpoint added here is unauthorized by default
 * instead of inheriting whatever the path rule happened to say.
 *
 * Authority strings, not roles. internal-identity seeds order:read and
 * order:update as resource+action rows and puts them on ORDER_MANAGER, so
 * hasRole('ORDER_MANAGER') would hard-code one role's current contents into this
 * service and break the moment an administrator composes a different one.
 */
@RestController
@RequestMapping("/api/v1/internal/orders")
public class InternalOrderController {

    private final InternalOrderService orders;

    public InternalOrderController(InternalOrderService orders) {
        this.orders = orders;
    }

    /**
     * Search across all customers. Every filter optional.
     *
     * @param customerEmail case-insensitive prefix, e.g. ?customerEmail=alice@
     * @param orderNumber   prefix, e.g. ?orderNumber=MS-20261102
     * @param placedFrom    inclusive, ISO-8601 instant: 2026-11-01T00:00:00Z
     * @param placedTo      inclusive
     */
    @GetMapping
    @PreAuthorize("hasAuthority('order:read')")
    public ResponseEntity<PageResponse<InternalOrderSummaryResponse>> search(
        @RequestParam(required = false) OrderStatus status,
        @RequestParam(required = false) String customerEmail,
        @RequestParam(required = false) String orderNumber,
        @RequestParam(required = false) Instant placedFrom,
        @RequestParam(required = false) Instant placedTo,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size) {

        return ResponseEntity.ok(orders.search(
            status, customerEmail, orderNumber, placedFrom, placedTo, page, size));
    }

    /**
     * The dashboard home page's order figures — TASK-204.
     *
     * DECLARED BEFORE /{orderId}, and that ordering is defensive rather than
     * load-bearing. Spring MVC's pattern comparator prefers a literal segment
     * over a template one, so /summary wins over /{orderId} whichever is
     * declared first — unlike Spring Cloud Gateway, where declaration order IS
     * the rule and v11.23 had to put the internal order route above the broad
     * internal-api predicate for exactly this reason. The two frameworks differ,
     * which is reason enough to write them in the order that reads correctly in
     * both. OrderStatsApiTest asserts the resolution rather than trusting it: if
     * the template ever won, "summary" would be parsed as a UUID and the page
     * would get a 400.
     *
     * `order:read`, the same permission as the search it summarises. A count is
     * strictly less than the rows it counts, so a figure nobody may derive from
     * search should not be readable here.
     *
     * @param days how many days of daily counts, clamped 1..90 by the service
     * @param zone an IANA zone id — the viewer's, not the server's. Defaults to
     *             UTC, which is a defensible default and almost never the right
     *             answer: see OrderRepository.countPerDay.
     */
    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('order:read')")
    public ResponseEntity<InternalOrderStatsResponse> summary(
        @RequestParam(defaultValue = "7") int days,
        @RequestParam(defaultValue = "UTC") String zone) {

        return ResponseEntity.ok(orders.stats(days, zone));
    }

    /**
     * One order in full — lines, shipping address, and the timeline with its
     * internal notes.
     *
     * 404 when it does not exist, where the customer endpoint returns 403. See
     * InternalOrderService for why the two differ.
     */
    @GetMapping("/{orderId}")
    @PreAuthorize("hasAuthority('order:read')")
    public ResponseEntity<InternalOrderDetailResponse> detail(@PathVariable UUID orderId) {
        return ResponseEntity.ok(orders.detail(orderId));
    }

    /**
     * Override an order's status.
     *
     * PATCH on a /status sub-resource rather than PUT on the order. The order is
     * a snapshot and almost every column is immutable — status is the only thing
     * that changes — so a PUT taking a whole order would invite a client to send
     * fields this service will silently ignore.
     *
     * Returns the updated detail rather than 204, so the dashboard sees the new
     * timeline entry without a second request.
     *
     * 409 on an illegal transition, with the permitted targets in the message.
     */
    @PatchMapping("/{orderId}/status")
    @PreAuthorize("hasAuthority('order:update')")
    public ResponseEntity<InternalOrderDetailResponse> changeStatus(
        @PathVariable UUID orderId,
        @Valid @RequestBody OrderStatusChangeRequest request) {

        return ResponseEntity.ok(orders.changeStatus(orderId, request));
    }
}
