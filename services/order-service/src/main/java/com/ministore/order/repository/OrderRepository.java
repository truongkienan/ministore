package com.ministore.order.repository;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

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
}
