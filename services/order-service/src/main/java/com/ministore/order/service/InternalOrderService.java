package com.ministore.order.service;

import com.ministore.common.exception.AuthenticationRequiredException;
import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.common.security.CurrentUser;
import com.ministore.common.web.PageResponse;
import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.repository.OrderRepository;
import com.ministore.order.repository.OrderSearchSpecification;
import com.ministore.order.repository.OrderStatusHistoryRepository;
import com.ministore.order.web.dto.DailyOrderCount;
import com.ministore.order.web.dto.InternalOrderDetailResponse;
import com.ministore.order.web.dto.InternalOrderStatsResponse;
import com.ministore.order.web.dto.InternalOrderSummaryResponse;
import com.ministore.order.web.dto.OrderStatusChangeRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Orders as the dashboard reads and changes them, TASK-096.
 *
 * The counterpart to OrderQueryService, and the difference between them is one
 * thing: no customer id. Every query there is scoped by the caller's own
 * identity, and every query here is not — a staff member with order:read may
 * read any order. That is also why these endpoints live on the separate
 * /api/v1/internal path with its own filter chain and its own issuer, rather
 * than as a role check on the customer-facing ones.
 *
 * 404 for a missing order here, where the customer side returns 403. The
 * customer side must not become an oracle for which order ids exist; this side
 * already answers that question legitimately through search, so hiding it would
 * be a pretence that costs a staff member the ability to tell "no such order"
 * from "no permission".
 */
@Service
public class InternalOrderService {

    private static final Logger log = LoggerFactory.getLogger(InternalOrderService.class);

    /** Same ceiling as the customer history: ?size=100000 must not pull the table. */
    private static final int MAX_PAGE_SIZE = 100;

    /** TASK-204. A quarter of daily buckets is a cheap ceiling; see stats(). */
    private static final int MAX_STATS_DAYS = 90;
    private static final int MIN_STATS_DAYS = 1;

    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final OrderStatusService statuses;

    private final OrderCancellationService cancellations;

    public InternalOrderService(OrderRepository orders,
                                OrderStatusHistoryRepository history,
                                OrderStatusService statuses,
                                OrderCancellationService cancellations) {
        this.orders = orders;
        this.history = history;
        this.statuses = statuses;
        this.cancellations = cancellations;
    }

    /**
     * One page of orders across all customers, newest first. Every filter
     * optional; no filter at all is the default dashboard listing.
     *
     * @param email       matched case-insensitively as a PREFIX, which is what
     *                    idx_orders_customer_email supports
     * @param orderNumber matched as a prefix against the unique index
     */
    @Transactional(readOnly = true)
    public PageResponse<InternalOrderSummaryResponse> search(OrderStatus status,
                                                             String email,
                                                             String orderNumber,
                                                             Instant placedFrom,
                                                             Instant placedTo,
                                                             int page,
                                                             int size) {
        // A reversed range returns an empty page from the query, which reads to
        // the user as "no such orders" rather than "you typed the dates the
        // wrong way round". Cross-field, so bean validation cannot express it.
        if (placedFrom != null && placedTo != null && placedFrom.isAfter(placedTo)) {
            throw new BadRequestException("INVALID_DATE_RANGE",
                "placedFrom must not be after placedTo.");
        }

        // The sort is in the Pageable because a Specification carries none, and
        // it is hard-coded HERE rather than taken from the caller: this method is
        // the only entry point, and idx_orders_placed_at is DESC, so a
        // client-supplied sort would quietly abandon it. The customer-facing
        // queries put the ordering in the repository method name, which is
        // stronger — a Specification cannot, and this is the closest equivalent.
        Pageable pageable = PageRequest.of(
            Math.max(page, 0), clampSize(size), Sort.by(Sort.Direction.DESC, "placedAt"));

        // The patterns are built HERE rather than in the Specification: what a
        // search term MEANS is a service decision, the query's shape is not.
        Page<Order> found = orders.findAll(
            OrderSearchSpecification.matching(
                status, emailPattern(email), prefixPattern(orderNumber),
                placedFrom, placedTo),
            pageable);

        return PageResponse.of(
            found.getContent().stream().map(InternalOrderSummaryResponse::from).toList(),
            found.getNumber(),
            found.getSize(),
            found.getTotalElements());
    }

    /**
     * The dashboard home page's order figures — TASK-204.
     *
     * TWO QUERIES, NOT FIFTEEN REQUESTS. See InternalOrderStatsResponse for why
     * this endpoint exists when v11.55 decided the stat cards should compose
     * existing ones instead: the charts are grouped series, which that decision
     * named as its own reversal trigger.
     *
     * @param days how many days the daily series covers, including today.
     *             Clamped to 1..90 rather than refused: a caller asking for 500
     *             wants "as much as I can have", and the response echoes
     *             windowDays back so it can see what it got. Ninety days of
     *             zero-filled buckets is 90 small objects, which is a cheap
     *             ceiling; the real reason for one is that the range scan grows
     *             with it.
     * @param zone an IANA zone id. See OrderRepository.countPerDay for why this
     *             is the caller's to supply.
     */
    @Transactional(readOnly = true)
    public InternalOrderStatsResponse stats(int days, String zone) {
        /*
         * VALIDATED HERE, BEFORE THE SQL. ZoneId.of throws DateTimeException for
         * an unknown id, and PostgreSQL throws its own for an unknown AT TIME
         * ZONE argument — the difference being that this one is a 400 naming the
         * zone and that one is an uncaught exception and a 500. The same reason
         * the reversed date range above is checked here.
         *
         * ZoneId.of ALSO REFUSES THE INJECTION SHAPE, which matters because the
         * zone reaches SQL as a bind parameter but is a string the caller chose.
         * A bind parameter is not interpolated, so this is defence in depth
         * rather than the only guard; it is worth having anyway, since the value
         * is small, enumerable and arrives from a URL.
         */
        String zoneId = zone == null || zone.isBlank() ? "UTC" : zone.trim();
        ZoneId cut;
        try {
            cut = ZoneId.of(zoneId);
        } catch (DateTimeException e) {
            throw new BadRequestException("UNKNOWN_TIME_ZONE",
                "'" + zoneId + "' is not a known IANA time zone id.");
        }

        int window = Math.min(Math.max(days, MIN_STATS_DAYS), MAX_STATS_DAYS);

        LocalDate today = LocalDate.now(cut);
        LocalDate first = today.minusDays(window - 1L);

        // Half-open: from the start of the first day to the start of TOMORROW,
        // so an order placed thirty seconds ago is in today's bucket. Both
        // boundaries are cut in the caller's zone, not the server's.
        Instant from = first.atStartOfDay(cut).toInstant();
        Instant to = today.plusDays(1).atStartOfDay(cut).toInstant();

        return new InternalOrderStatsResponse(
            statusCounts(), dailyCounts(from, to, zoneId, first, window),
            orders.count(), window, zoneId);
    }

    /** Every status present, then the seven-or-so absent ones filled with 0. */
    private Map<OrderStatus, Long> statusCounts() {
        /*
         * EnumMap, so the JSON object's keys come out in the enum's declaration
         * order — PENDING, CONFIRMED, PAID, … — which is roughly the lifecycle
         * order and therefore the order a bar chart should draw them in. A
         * HashMap would scatter them by hash and the chart's categories would
         * appear in an arbitrary but stable-looking sequence, which is worse
         * than obviously arbitrary.
         */
        Map<OrderStatus, Long> counts = new EnumMap<>(OrderStatus.class);
        for (OrderStatus status : OrderStatus.values()) {
            counts.put(status, 0L);
        }

        for (Object[] row : orders.countByStatus()) {
            counts.put((OrderStatus) row[0], ((Number) row[1]).longValue());
        }

        return counts;
    }

    /**
     * The daily series, zero-filled across the whole window.
     *
     * The query returns only days that have orders, so this walks the window and
     * fills from a lookup rather than iterating the query's rows. See
     * DailyOrderCount for why a chart must not simply omit quiet days.
     */
    private List<DailyOrderCount> dailyCounts(Instant from, Instant to, String zone,
                                              LocalDate first, int window) {
        Map<LocalDate, Long> found = new HashMap<>();
        for (Object[] row : orders.countPerDay(from, to, zone)) {
            found.put(asLocalDate(row[0]), ((Number) row[1]).longValue());
        }

        List<DailyOrderCount> series = new ArrayList<>(window);
        for (int i = 0; i < window; i++) {
            LocalDate day = first.plusDays(i);
            series.add(new DailyOrderCount(day, found.getOrDefault(day, 0L)));
        }

        return series;
    }

    /**
     * The `day` column of a native query, whatever the driver chose to call it.
     *
     * THIS WAS WRITTEN AS A BLIND CAST TO java.sql.Date AND IT WAS WRONG. A
     * `::date` column of an untyped native query has no declared Java type —
     * nothing in the query, the repository signature or JPA says what comes
     * back — so the answer is whichever the driver and the Hibernate version
     * agree on. Here it is java.time.LocalDate, observed by the cast failing
     * with a ClassCastException on the first run with rows in the table; an
     * older pgjdbc returns java.sql.Date, which is what the first version
     * assumed from memory.
     *
     * Both are accepted rather than one of them pinned, because this is exactly
     * the kind of dependency-version detail that changes under a routine upgrade
     * and fails at runtime rather than at compile time. The unknown case throws
     * with the type NAMED, so the next surprise is diagnosable in one line
     * instead of being a ClassCastException two frames deep.
     *
     * No zone conversion in either branch, and that is the important half: the
     * SQL already cut the day in the caller's zone, so re-interpreting the
     * result here would shift the whole series by a day — which is the precise
     * bug the zone parameter exists to prevent.
     */
    private static LocalDate asLocalDate(Object day) {
        if (day instanceof LocalDate local) {
            return local;
        }
        if (day instanceof java.sql.Date sql) {
            return sql.toLocalDate();
        }
        throw new IllegalStateException(
            "The daily-count query returned a date as " + day.getClass().getName()
                + ", which InternalOrderService cannot read. See asLocalDate.");
    }

    /** One order with its lines and its full timeline, internal notes included. */
    @Transactional(readOnly = true)
    public InternalOrderDetailResponse detail(UUID orderId) {
        Order order = orders.findByIdWithItems(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order", orderId));

        return InternalOrderDetailResponse.of(
            order, history.findByOrderIdOrderByCreatedAtAsc(orderId));
    }

    /**
     * A staff override of an order's status.
     *
     * Deliberately NOT @Transactional. OrderStatusService.transition opens its
     * own, and letting it commit before the re-read below means two things: the
     * outbox row carrying the audit entry is durable by the time this returns,
     * and the detail we hand back is a fresh read rather than the in-flight
     * entity — whose `items` is a lazy proxy, since transition loads the order
     * with findById.
     *
     * The transition RULES are not duplicated here. An illegal change is a 409
     * from transition, an unknown order a 404, and the audit entry is written
     * there too — because the STAFF check lives in transition, every staff path
     * is audited by construction rather than by a controller remembering to.
     *
     * CANCELLED IS ROUTED ELSEWHERE, and that branch is TASK-098 closing a gap
     * this method had. Cancelling needs an OrderCancelled event in the SAME
     * transaction as the status change, so inventory releases the hold; this
     * method is deliberately non-transactional, so it cannot host that. Without
     * the branch a staff cancellation set the status and published nothing,
     * leaving the stock held against an order that looked cancelled to everyone
     * but inventory.
     */
    public InternalOrderDetailResponse changeStatus(UUID orderId,
                                                    OrderStatusChangeRequest request) {
        String actor = currentInternalUserId();

        log.info("Internal user {} is moving order {} to {}", actor, orderId, request.status());

        if (request.status() == OrderStatus.CANCELLED) {
            cancellations.cancelByStaff(
                orderId, request.reason(), request.internalNote(), actor);
        } else {
            statuses.transition(orderId, request.status(),
                request.reason(), request.internalNote(), actor);
        }

        return detail(orderId);
    }

    /**
     * The internal user's id, for order_status_history.changed_by.
     *
     * KNOWN LIMIT: a service token reaching this endpoint with an order:update
     * scope would be recorded by its subject and audited as STAFF, because
     * TrackingActor treats anything that is not the literal SYSTEM or CUSTOMER
     * as a person. No such caller exists today — TASK-097's saga calls
     * OrderStatusService in-process and passes SYSTEM itself — so this is
     * recorded rather than guarded against, and should be revisited if a service
     * ever does call in over HTTP.
     */
    private static String currentInternalUserId() {
        return CurrentUser.id()
            .map(UUID::toString)
            .orElseThrow(() -> new AuthenticationRequiredException(
                "An internal user id is required to change an order's status."));
    }

    /**
     * A lowercased prefix pattern, to match the query's lower(customer_email).
     *
     * Locale.ROOT, not the default locale. String.toLowerCase() with no argument
     * uses the JVM's locale, and a Turkish one maps 'I' to 'ı' — so a server
     * started with that locale would stop matching any email containing a
     * capital I, while every test on an English machine passed.
     *
     * Java's lowercasing and PostgreSQL's lower() must agree for the comparison
     * to work at all. For ASCII they do, and an address outside ASCII is a
     * problem this does not claim to solve.
     */
    private static String emailPattern(String email) {
        String prefix = prefixPattern(email);
        return prefix == null ? null : prefix.toLowerCase(Locale.ROOT);
    }

    /**
     * Raw input into a safe LIKE prefix pattern, or null when there is nothing
     * to match on.
     *
     * The escaping matters: '%' and '_' are LIKE wildcards, so without it a
     * staff member searching for "a_b@" would also match "axb@" and one
     * searching "%" would match every order in the system while appearing to
     * filter. Backslash first, or it would double-escape the escapes it adds.
     * PostgreSQL's default LIKE escape is backslash, so no ESCAPE clause is
     * needed — asserted rather than assumed, in InternalOrderApiTest.
     */
    private static String prefixPattern(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String escaped = raw.trim()
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_");

        return escaped + "%";
    }

    private static int clampSize(int size) {
        if (size <= 0) {
            return 20;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}
