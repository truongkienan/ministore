package com.ministore.customer.web;

import com.ministore.common.web.PageResponse;
import com.ministore.customer.service.InternalCustomerService;
import com.ministore.customer.web.dto.InternalCustomerSummaryResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The dashboard's customer lookup — TASK-205.
 *
 * THE FIRST REQUEST customer-service's INTERNAL FILTER CHAIN HAS EVER SERVED,
 * because that chain is new in this task. Until now `application.yml` said
 * "nothing in this service answers to a dashboard token", and it was true.
 *
 * WHY THIS ENDPOINT HAD TO BE WRITTEN AT ALL, since the task was nominally a
 * page: TASK-080's customer endpoints authorize by OWNERSHIP, comparing the
 * token subject against the row, so an internal token has no path through them
 * BY DESIGN — and none of them lists anybody. v11.18 recorded the page as
 * blocked on "an internal-facing endpoint that does not exist"; this is it.
 * `SecurityConfig` records why it lives here rather than anywhere else.
 *
 * @PreAuthorize rather than a path rule in SecurityConfig, following
 * order-service. The chain's job is "which issuer signed this"; the method's is
 * "may this person do this". Keeping them apart means a new endpoint added here
 * is unauthorized BY DEFAULT instead of inheriting whatever the path rule
 * happened to say.
 *
 * `customer:read` IS A SEEDED PERMISSION, NOT A NEW ONE. internal-identity's
 * seed puts it on ORDER_MANAGER — v11.19 corrects v11.18, which named a
 * SUPPORT_AGENT role that the seed does not define — and it has existed with no
 * endpoint behind it since Phase 4. So this task grants nobody anything; it
 * gives an existing grant something to do.
 *
 * READ ONLY. See InternalCustomerService for why a staff write is a separate
 * task rather than a missing verb.
 */
@RestController
@RequestMapping("/api/v1/internal/customers")
public class InternalCustomerController {

    private final InternalCustomerService customers;

    public InternalCustomerController(InternalCustomerService customers) {
        this.customers = customers;
    }

    /**
     * Search across all customers. Every filter optional; no filter at all is
     * the default dashboard listing, newest profile first.
     *
     * @param email case-insensitive PREFIX, e.g. ?email=alice@ — a contains
     *              search would need pg_trgm, which V3 deliberately does not add
     * @param name  case-insensitive prefix of the full name
     * @param phone matched EXACTLY, because its index is a plain btree
     */
    @GetMapping
    @PreAuthorize("hasAuthority('customer:read')")
    public ResponseEntity<PageResponse<InternalCustomerSummaryResponse>> search(
        @RequestParam(required = false) String email,
        @RequestParam(required = false) String name,
        @RequestParam(required = false) String phone,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size) {

        return ResponseEntity.ok(customers.search(email, name, phone, page, size));
    }

    /**
     * One customer's profile.
     *
     * 404 when there is no row, where the customer-facing endpoint returns 403.
     * See InternalCustomerService for why the two differ — and note that a 404
     * here does NOT mean the account does not exist: the profile row arrives by
     * Kafka 1–2 seconds after registration (TASK-081).
     *
     * NO LITERAL SUB-PATH EXISTS ON THIS CONTROLLER, so there is nothing for
     * `{customerId}` to shadow. TASK-204 had to assert that `/summary` beat
     * `/{orderId}` on order-service; if a literal is ever added here, the same
     * assertion belongs with it.
     */
    @GetMapping("/{customerId}")
    @PreAuthorize("hasAuthority('customer:read')")
    public ResponseEntity<InternalCustomerSummaryResponse> detail(@PathVariable UUID customerId) {
        return ResponseEntity.ok(customers.detail(customerId));
    }
}
