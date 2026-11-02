package com.ministore.order.repository;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

/**
 * JpaSpecificationExecutor is here for TASK-096's dashboard search alone. Every
 * other read on this interface is a fixed query, which is the better default —
 * a Specification is worth its indirection only when the SHAPE of the SQL has
 * to change per request, and only the dashboard's five optional filters do.
 */
public interface OrderRepository extends JpaRepository<Order, UUID>,
                                         JpaSpecificationExecutor<Order> {

    /**
     * The duplicate-submit recovery. Used ONLY after a unique-index violation has
     * already told us a row exists — never as a pre-insert check.
     *
     * Calling this first and inserting if absent is the read-then-write that
     * loses under concurrency: two submits with one key both see nothing, both
     * proceed, and one dies on the index as a 500. Backed by
     * uq_orders_customer_idempotency, so this lookup is an index hit.
     *
     * JOIN FETCH is not an optimisation here, it is required. The caller
     * serialises order.getItems() after this returns, by which time the
     * repository's own transaction has closed — and open-in-view is false, as it
     * should be. Without the fetch the collection is an uninitialised proxy and
     * mapping it throws LazyInitializationException.
     *
     * The create path needs no such query: there, items is the in-memory list
     * addItem() populated, never a proxy. That is why the happy path worked
     * while this one did not.
     */
    @Query("""
        select o from Order o
        left join fetch o.items
        where o.customerId = :customerId and o.idempotencyKey = :idempotencyKey
        """)
    Optional<Order> findByCustomerIdAndIdempotencyKey(@Param("customerId") UUID customerId,
                                                      @Param("idempotencyKey") String idempotencyKey);

    // ----------------------------------------------------- TASK-094, reads only

    /**
     * One page of a customer's orders, newest first.
     *
     * Sorted by placedAt DESC in the method NAME rather than by a Pageable's
     * sort, so a caller cannot pass a different one: TASK-090 created
     * idx_orders_customer_placed on (customer_id, placed_at DESC) for exactly
     * this page, and sorting by created_at or id would silently not use it.
     *
     * NO join fetch, deliberately. The list response carries no lines — a
     * customer scanning their history wants dates, totals and statuses — and
     * fetching a collection alongside a page makes Hibernate load every row and
     * paginate in memory, which it warns about as HHH90003004.
     */
    Page<Order> findByCustomerIdOrderByPlacedAtDesc(UUID customerId, Pageable pageable);

    /** The same page, filtered. Uses the same index, with status as a filter. */
    Page<Order> findByCustomerIdAndStatusOrderByPlacedAtDesc(UUID customerId,
                                                             OrderStatus status,
                                                             Pageable pageable);

    /**
     * One order with its lines, for the detail endpoint.
     *
     * JOIN FETCH for the same reason as the idempotency recovery above, and it
     * is the same mistake waiting to happen: the detail response serialises
     * getItems(), open-in-view is false, and without the fetch this throws
     * LazyInitializationException after the transaction has closed. TASK-092
     * learned that one the expensive way.
     *
     * Scoped by customerId in the QUERY rather than loaded and then checked, so
     * another customer's order is simply not returned. A load-then-compare would
     * work too, and would mean the row briefly existed in memory on a path that
     * is about to refuse it.
     */
    @Query("""
        select o from Order o
        left join fetch o.items
        where o.id = :orderId and o.customerId = :customerId
        """)
    Optional<Order> findByIdAndCustomerIdWithItems(@Param("orderId") UUID orderId,
                                                   @Param("customerId") UUID customerId);

    // ------------------------------------------- TASK-096, the dashboard search

    // The dashboard search is a SPECIFICATION — see OrderSearchSpecification,
    // and JpaSpecificationExecutor above, which is what supplies findAll(spec,
    // pageable).
    //
    // It was first written as a @Query with nullable parameters, on the
    // reasoning that five optional filters is small enough that one readable
    // JPQL string beats an assembled predicate chain. That was wrong twice over,
    // and both failures are worth keeping here because the @Query version looks
    // more readable right up until it runs:
    //
    //   1. `(:placedFrom is null or o.placedAt >= :placedFrom)` renders ONE
    //      named parameter as TWO independent JDBC binds, and the `is null` one
    //      carries no type. PostgreSQL answers "could not determine data type of
    //      parameter $7". Enums and strings survived it; Instant did not.
    //
    //   2. Hibernate emits `like ? escape ''` — an EMPTY escape character, which
    //      in PostgreSQL means no escape processing at all. So LIKE-escaping the
    //      user's '%' and '_' in Java silently did nothing, and a staff member
    //      searching "%" would have matched every order while appearing to
    //      filter.
    //
    // A third reason was claimed here and is FALSE, recorded so nobody acts on
    // it: that `? IS NULL OR col = ?` is not sargable and would stop the planner
    // using V4's indexes. An EXPLAIN of both shapes against 50,000 rows returned
    // the IDENTICAL plan — PostgreSQL folds the null test once the parameter has
    // a value and uses idx_orders_customer_email either way. The two reasons
    // above are sufficient on their own; this one was never true.

    /**
     * One order with its lines, for the dashboard detail view.
     *
     * NOT scoped by customer, unlike findByIdAndCustomerIdWithItems — that is
     * the whole difference between the two endpoints, and the reason this one
     * sits behind `order:read` on the internal filter chain. A dashboard user
     * with the permission may read any order; a customer may read only their
     * own.
     *
     * JOIN FETCH for the same reason as the customer-facing query: the response
     * serialises getItems() after the transaction closes, and open-in-view is
     * false.
     */
    @Query("""
        select o from Order o
        left join fetch o.items
        where o.id = :orderId
        """)
    Optional<Order> findByIdWithItems(@Param("orderId") UUID orderId);
}
