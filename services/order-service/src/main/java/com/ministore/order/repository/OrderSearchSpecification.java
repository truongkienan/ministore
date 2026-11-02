package com.ministore.order.repository;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The dashboard's order search, TASK-096.
 *
 * A Specification rather than a @Query with nullable parameters, for two
 * reasons, both of them defects the @Query version actually had:
 *
 *   — Hibernate renders one named parameter in `:x is null or col = :x` as TWO
 *     JDBC binds, and the `is null` one is untyped. PostgreSQL rejects it
 *     outright — "could not determine data type of parameter $7" — for an
 *     Instant. Enums and strings happened to survive it, which is worse than if
 *     none had.
 *   — Hibernate's @Query LIKE emits `escape ''`, an EMPTY escape character,
 *     which disables escape processing entirely. cb.like(x, pattern, ESCAPE)
 *     below sets it explicitly, and that is the only reason a literal '%' in a
 *     search term stays literal.
 *
 * NOT because of sargability. That was claimed while writing this and an EXPLAIN
 * disproved it: both shapes produce the same plan and use the same index.
 * OrderRepository's comment keeps the full account.
 *
 * Every pattern arrives FINISHED — lowercased, escaped, '%'-terminated — built
 * by InternalOrderService. This class decides the query's shape; it does not
 * decide what a search term means.
 */
public final class OrderSearchSpecification {

    /** The escape character for LIKE, declared rather than defaulted. */
    private static final char ESCAPE = '\\';

    private OrderSearchSpecification() {
    }

    /**
     * @param status             null for every status
     * @param emailPattern      lowercased, escaped, '%'-terminated; or null
     * @param orderNumberPattern escaped, '%'-terminated; or null
     * @param placedFrom        inclusive lower bound, or null
     * @param placedTo          inclusive upper bound, or null
     */
    public static Specification<Order> matching(OrderStatus status,
                                                String emailPattern,
                                                String orderNumberPattern,
                                                Instant placedFrom,
                                                Instant placedTo) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (emailPattern != null) {
                // lower() on the COLUMN, matching idx_orders_customer_email's
                // expression exactly. An index on lower(customer_email) is used
                // only by a predicate that also says lower(customer_email).
                predicates.add(cb.like(
                    cb.lower(root.get("customerEmail")), emailPattern, ESCAPE));
            }
            if (orderNumberPattern != null) {
                // No lower(): order numbers are generated as MS-YYYYMMDD-NNNN
                // and are upper-case by construction, so the unique index on the
                // raw column serves this and a lower() would abandon it.
                predicates.add(cb.like(
                    root.get("orderNumber"), orderNumberPattern, ESCAPE));
            }
            if (placedFrom != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("placedAt"), placedFrom));
            }
            if (placedTo != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("placedAt"), placedTo));
            }

            // No filters at all is the default dashboard listing, and conjunction()
            // is how that becomes "every order" rather than an empty page. Returning
            // null would also work and would rely on Spring Data's handling of it;
            // saying it outright is one less thing to know.
            if (predicates.isEmpty()) {
                return cb.conjunction();
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}
