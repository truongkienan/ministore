package com.ministore.customer.service;

import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.common.web.PageResponse;
import com.ministore.customer.domain.Customer;
import com.ministore.customer.repository.CustomerRepository;
import com.ministore.customer.web.dto.InternalCustomerSummaryResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Customers as the dashboard reads them — TASK-205.
 *
 * The counterpart to `CustomerProfileService`, and the difference between them
 * is one thing: no customer id from the token. Every query there is scoped to
 * the caller's own row — which is exactly why an internal token has no path
 * through those endpoints and why this class had to exist for the dashboard to
 * list anybody. TASK-205's status called that "the substantive part of this task
 * rather than the page", and it was right.
 *
 * READ ONLY, DELIBERATELY. Staff can look a customer up and cannot change them:
 * `customer:read` is the only permission internal-identity seeds for this
 * resource, and `customers` rows are maintained by the customer themselves
 * through TASK-080 and by the `CustomerRegistered` consumer. A staff edit would
 * need its own permission, its own audit entry and a decision about what happens
 * when the customer edits the same field — none of which any requirement asks
 * for. Adding a write here later is a task, not a line.
 */
@Service
public class InternalCustomerService {

    private static final Logger log = LoggerFactory.getLogger(InternalCustomerService.class);

    /** The same ceiling the order and user listings use: ?size=100000 must not pull the table. */
    private static final int MAX_PAGE_SIZE = 100;

    private final CustomerRepository customers;

    public InternalCustomerService(CustomerRepository customers) {
        this.customers = customers;
    }

    /**
     * One page of customers, newest profile first. Every filter optional.
     *
     * @param email a case-insensitive PREFIX, e.g. `alice@` — see V3's indexes
     *              for why prefix and not contains
     * @param name  a case-insensitive prefix of the full name
     * @param phone matched EXACTLY; `idx_customers_phone` is a plain btree
     */
    @Transactional(readOnly = true)
    public PageResponse<InternalCustomerSummaryResponse> search(String email,
                                                                String name,
                                                                String phone,
                                                                int page,
                                                                int size) {
        /*
         * THE SORT IS NOT THE CALLER'S. `idx_customers_created_at` is DESC and
         * this is the only entry point, so a client-supplied sort would quietly
         * abandon it — the same call InternalOrderService makes, and for the same
         * reason.
         */
        Page<Customer> found = customers.search(
            prefix(email), prefix(name), exact(phone),
            PageRequest.of(Math.max(page, 0), clampSize(size)));

        return PageResponse.of(
            found.getContent().stream().map(InternalCustomerSummaryResponse::from).toList(),
            found.getNumber(),
            found.getSize(),
            found.getTotalElements());
    }

    /**
     * One customer by id. 404 when absent.
     *
     * 404 RATHER THAN 403, which is the opposite of the customer-facing side and
     * is the same split order-service documents. A customer must not be able to
     * discover which ids exist, so TASK-080 answers 403 for somebody else's row.
     * A staff member with `customer:read` may legitimately ask that question
     * through the search above, so hiding it here would be a pretence that costs
     * them the ability to tell "no such customer" from "no permission".
     *
     * AND THE PROFILE ROW MAY GENUINELY NOT EXIST YET. `CustomerRegistered`
     * arrives 1–2 seconds after registration (TASK-081), so an account created a
     * moment ago has no row here. A 404 is honest about that; it does not mean
     * the account does not exist, which is why the message says "profile".
     */
    @Transactional(readOnly = true)
    public InternalCustomerSummaryResponse detail(UUID customerId) {
        return customers.findById(customerId)
            .map(InternalCustomerSummaryResponse::from)
            .orElseThrow(() -> new ResourceNotFoundException("Customer profile", customerId));
    }

    /**
     * A search term as a prefix pattern, or null for "no filter".
     *
     * WILDCARDS ARE STRIPPED, NOT ESCAPED. `OrderRepository` records that
     * Hibernate emits `like ? escape ''` — an empty escape character, which in
     * PostgreSQL means no escape processing at all — so escaping `%` and `_` in
     * Java silently did nothing and a staff member searching "%" matched every
     * order while appearing to filter. Removing them cannot be defeated that
     * way, and a support agent typing `%` wants no results rather than all of
     * them.
     *
     * Blank is treated as absent: an empty search box must not filter to the
     * empty string.
     *
     * ONE BLANK CHECK, NOT TWO — a break probe found the first version carried
     * both. It read `if (term == null || term.isBlank())` AND ended with
     * `stripped.isEmpty() ? null : stripped`, and removing the `isBlank()` half
     * broke nothing: trimming a blank string yields an empty one, which the
     * second check already turns into null. The FIFTH redundant guard this
     * codebase has found hiding behind a later check (v11.33, v11.35 twice,
     * v11.40, and this). The surviving check is the one that also catches a term
     * made entirely of wildcards, which the `isBlank()` version could not.
     *
     * AND NO TEST ASSERTS THE SURVIVING CHECK, WHICH IS HONEST RATHER THAN A
     * GAP. Both columns this method feeds — `email` and `full_name` — are NOT
     * NULL, so an empty term reaching the query as `lower(col) like '' || '%'`
     * becomes `like '%'` and matches every row: the same answer as no filter at
     * all. The check is therefore DEFENSIVE and unobservable through this
     * endpoint, and a break probe reports it uncaught for that reason rather
     * than because coverage is missing. It is kept because it costs nothing and
     * would matter the moment a nullable column were searched this way — where
     * `like '%'` excludes NULLs and no-filter does not. Contriving a test for an
     * effect that cannot be observed would be worse than saying so.
     *
     * `exact()` BELOW IS THE OPPOSITE CASE and IS covered: `=` on a blank term
     * collapses the listing to nobody.
     */
    private static String prefix(String term) {
        if (term == null) {
            return null;
        }

        String stripped = term.trim().replace("%", "").replace("_", "");
        return stripped.isEmpty() ? null : stripped;
    }

    /**
     * Exact match, trimmed; blank is absent.
     *
     * HERE THE BLANK CHECK IS NOT REDUNDANT, unlike in `prefix` above, and the
     * difference is worth stating because the two methods look parallel. There
     * is no wildcard-stripping step and therefore no second emptiness check, so
     * without this a blank phone field would send `c.phone = ''` and filter the
     * listing down to nobody.
     */
    private static String exact(String term) {
        return term == null || term.isBlank() ? null : term.trim();
    }

    private static int clampSize(int size) {
        if (size < 1) {
            return 1;
        }
        if (size > MAX_PAGE_SIZE) {
            log.debug("Clamping requested page size {} to {}", size, MAX_PAGE_SIZE);
            return MAX_PAGE_SIZE;
        }
        return size;
    }
}
