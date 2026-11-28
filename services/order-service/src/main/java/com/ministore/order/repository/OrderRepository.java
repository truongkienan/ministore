package com.ministore.order.repository;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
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
    //      named parameter as TWO independent JDBC binds, each typed on its own.
    //      PostgreSQL answers "could not determine data type of parameter $7".
    //
    //      THE SECOND SENTENCE HERE USED TO READ "Enums and strings survived it;
    //      Instant did not", and TASK-205 proved that misleading. It is true of
    //      the usage in THIS file and false as a general rule: the condition is
    //      a bind position with no type CONTEXT, not a particular Java type.
    //      `CustomerRepository.search` hit it on a String, inside `lower(?)` —
    //      PostgreSQL inferred `bytea` and answered "function lower(bytea) does
    //      not exist". The fix there was to cast EVERY occurrence of the
    //      parameter rather than only the `is null` one, which is also why that
    //      query could stay a readable @Query where this one could not.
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

    // ------------------------------------------------- TASK-097, the saga

    /**
     * The order, LOCKED for the duration of the caller's transaction.
     *
     * This is the load-bearing piece of the saga's correctness, not an
     * optimisation. inventory-service emits one InventoryReserved per variant,
     * keyed by variantId, so an order's lines land on different partitions of
     * inventory-events and are consumed CONCURRENTLY. Two consumers each
     * recording a line and then counting would both see an incomplete count
     * under READ COMMITTED — neither confirms, and the order hangs at PENDING
     * with its stock held until the reservation timeout releases it. A lost
     * update whose symptom is an order that simply never progresses.
     *
     * SELECT ... FOR UPDATE on the order row serialises every decision about
     * ONE order while leaving different orders fully concurrent, which is the
     * granularity this needs.
     *
     * NO JOIN FETCH, and that is a hard constraint rather than a choice. This
     * was first written as `left join fetch o.items` with the lock, which is
     * valid JPQL and parses at bootstrap — and PostgreSQL refuses it at runtime:
     * "FOR UPDATE cannot be applied to the nullable side of an outer join."
     * A LEFT JOIN makes order_items the nullable side, and row locks cannot be
     * taken on rows that might not exist.
     *
     * So the lock is taken alone and the confirm path re-reads with
     * findByIdWithItems when it actually needs the lines — which is only for an
     * order about to be confirmed, so a PAYPAL order never fetches them at all.
     * Both reads are in one transaction and one persistence context, so the
     * second is cheap.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :orderId")
    Optional<Order> lockById(@Param("orderId") UUID orderId);

    /**
     * How many DISTINCT variants this order expects to have reserved.
     *
     * DISTINCT, because order_items may list the same variant on two lines and
     * inventory-service merges them before reserving — so it emits ONE event for
     * that variant. Counting rows here would make such an order wait forever for
     * an event that is never coming: it would expect two reservations and
     * receive one, and nothing would ever confirm it.
     *
     * The single subtlest thing in this task, and invisible until an order
     * happens to contain a duplicate line.
     */
    @Query("""
        select count(distinct i.variantId) from OrderItem i
        where i.order.id = :orderId
        """)
    long countDistinctVariants(@Param("orderId") UUID orderId);

    // -------------------------------- TASK-204, the dashboard home page's charts

    /**
     * How many orders sit in each status, across every customer.
     *
     * Returns only the statuses that have at least one order — a GROUP BY cannot
     * invent a row for a status nothing is in — so the SERVICE zero-fills the
     * other seven. Handing this through unpadded is how a bar chart's categories
     * silently reorder themselves between page loads.
     *
     * Object[] rather than a projection interface or a constructor expression.
     * The constructor expression is the tempting one — `select new
     * DailyOrderCount(...)` reads beautifully — and it would put a web DTO's
     * class name inside a JPQL string, which means the repository can no longer
     * be compiled without the web layer and a rename breaks at bootstrap rather
     * than at compile time. Two columns of a documented shape do not need that.
     *
     * Each row is {OrderStatus, Long}: Hibernate maps the enum back through the
     * same @Enumerated(STRING) the entity declares, and count() is a long.
     */
    @Query("select o.status, count(o) from Order o group by o.status")
    List<Object[]> countByStatus();

    /**
     * Orders per calendar day over a window, oldest first.
     *
     * NATIVE, because this needs a cast JPQL has no way to write. The grouping
     * key is a calendar DATE in a named time zone, and `placed_at AT TIME ZONE
     * :zone` converts the stored timestamptz into local wall-clock time before
     * `::date` cuts it. JPQL's function() escape could reach date_trunc, but
     * date_trunc returns a timestamp — so the group key would still carry a time
     * and midnight-in-Hanoi and midnight-in-UTC would be two different buckets
     * on the same day.
     *
     * THE ZONE IS A PARAMETER AND THAT IS THE POINT. Nothing in this project
     * configures a time zone — grep finds no ZoneId and no spring.jackson
     * time-zone setting — so the container's default decides, which on CI is UTC
     * and on a developer's machine is not. "Orders today" is a question about
     * the operator's day: with a seven-hour offset, every order placed in Hanoi
     * before 07:00 lands in UTC's yesterday, so a morning shift would open the
     * dashboard and see nothing it had just done. The caller supplies the zone;
     * the service validates it before it ever reaches this SQL, because an
     * unknown zone here is a PostgreSQL error and therefore a 500.
     *
     * NO ORDER BY, AND THAT IS DELIBERATE RATHER THAN AN OMISSION. The clause
     * was here and a break probe found that reversing it to DESC changed
     * nothing: the service zero-fills by WALKING THE WINDOW day by day and
     * looking each one up, so these rows are consumed as a map and their
     * sequence is never read. An ORDER BY nothing depends on costs a sort and,
     * worse, tells the next reader that the order matters — which is how a
     * future change comes to rely on it. The series' order is
     * InternalOrderService.dailyCounts's to guarantee, and it does.
     *
     * HALF-OPEN RANGE — `>= :from AND < :to`. An inclusive upper bound built
     * from end-of-day needs a sentinel like 23:59:59.999999, which is both a
     * precision guess and wrong for the microsecond before midnight;
     * `< startOfNextDay` has neither problem. idx_orders_placed_at serves the
     * range scan.
     *
     * Each row is {a date, Long} — and WHICH date type is not knowable from
     * here. An untyped native query declares nothing, so the `::date` column
     * comes back as whatever the driver and Hibernate version agree on:
     * java.time.LocalDate with the current pair, java.sql.Date with older
     * pgjdbc. InternalOrderService.asLocalDate accepts both and names anything
     * else, having been written as a blind java.sql.Date cast first and failed.
     */
    @Query(value = """
        SELECT (placed_at AT TIME ZONE :zone)::date AS day, count(*) AS total
        FROM orders
        WHERE placed_at >= :from AND placed_at < :to
        GROUP BY day
        """, nativeQuery = true)
    List<Object[]> countPerDay(@Param("from") Instant from,
                               @Param("to") Instant to,
                               @Param("zone") String zone);
}
