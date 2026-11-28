package com.ministore.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The dashboard home page's order figures — TASK-204.
 *
 * A separate class from InternalOrderApiTest, which is already 800 lines and
 * about search, detail and status changes. Same shape otherwise: real signed
 * tokens in a real Authorization header, orders inserted directly rather than
 * placed through checkout, and for the same reason — driving five stubbed
 * upstreams to test two GROUP BY statements would test the stubs.
 *
 * WHAT THIS CLASS IS REALLY FOR. The endpoint is two aggregate queries, which
 * is the kind of code that looks obviously right and has four ways to be
 * quietly wrong: a native cast that does not run, a time zone that silently
 * becomes the server's, absent buckets that collapse a chart's x-axis, and a
 * literal path segment losing to a UUID template. Each has a test here, and
 * none of them would fail loudly in production — they would draw a plausible
 * chart of the wrong thing.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class OrderStatsApiTest extends AbstractIntegrationTest {

    private static final String SUMMARY = "/api/v1/internal/orders/summary";

    private static final String READ = "order:read";
    private static final String UPDATE = "order:update";

    /** UTC+7, no daylight saving — the store's own zone, and the one that bites. */
    private static final String HANOI = "Asia/Ho_Chi_Minh";

    @Autowired private MockMvc mvc;

    private final UUID staff = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();

    // ===================================================================
    //  That the queries RUN — the native cast and the enum group-by
    // ===================================================================

    /**
     * THE test this class exists for first, and it is the sibling of
     * InternalOrderApiTest's "the query runs at all".
     *
     * `(placed_at AT TIME ZONE :zone)::date` is a native cast with a bound
     * parameter inside it, which is exactly the shape that failed in TASK-096 —
     * PostgreSQL answering "could not determine data type of parameter" for a
     * bind it could not infer. Nothing about this compiles differently if the
     * SQL is wrong; it throws at first execution.
     */
    @Test
    void theSummaryRunsBothAggregatesAndReturnsTheWholeShape() throws Exception {
        insertOrder(alice, "PENDING", hoursAgo(2));
        insertOrder(alice, "DELIVERED", hoursAgo(3));

        mvc.perform(get(SUMMARY).param("zone", HANOI)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalOrders").value(2))
            .andExpect(jsonPath("$.windowDays").value(7))
            .andExpect(jsonPath("$.zone").value(HANOI))
            .andExpect(jsonPath("$.countsByStatus.PENDING").value(1))
            .andExpect(jsonPath("$.countsByStatus.DELIVERED").value(1))
            .andExpect(jsonPath("$.ordersPerDay.length()").value(7));
    }

    /**
     * EVERY STATUS IS PRESENT, INCLUDING THE SEVEN WITH NOTHING IN THEM.
     *
     * A GROUP BY cannot invent a row for a status no order is in, so the service
     * zero-fills. Without it a bar chart's categories appear and disappear as
     * trade moves between states — the bars reorder themselves between two page
     * loads, which looks like a rendering bug and is a data one.
     */
    @Test
    void everyStatusIsPresentEvenWithNoOrdersInIt() throws Exception {
        insertOrder(alice, "PENDING", hoursAgo(1));

        mvc.perform(get(SUMMARY)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.countsByStatus.PENDING").value(1))
            .andExpect(jsonPath("$.countsByStatus.CONFIRMED").value(0))
            .andExpect(jsonPath("$.countsByStatus.PAID").value(0))
            .andExpect(jsonPath("$.countsByStatus.PROCESSING").value(0))
            .andExpect(jsonPath("$.countsByStatus.SHIPPED").value(0))
            .andExpect(jsonPath("$.countsByStatus.DELIVERED").value(0))
            .andExpect(jsonPath("$.countsByStatus.CANCELLED").value(0))
            .andExpect(jsonPath("$.countsByStatus.REFUNDED").value(0));
    }

    /** An empty table is a page of zeroes, not an error and not an empty object. */
    @Test
    void anEmptyTableStillReturnsEveryBucket() throws Exception {
        mvc.perform(get(SUMMARY).param("days", "3")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalOrders").value(0))
            .andExpect(jsonPath("$.countsByStatus.length()").value(8))
            .andExpect(jsonPath("$.ordersPerDay.length()").value(3))
            .andExpect(jsonPath("$.ordersPerDay[0].count").value(0))
            .andExpect(jsonPath("$.ordersPerDay[2].count").value(0));
    }

    // ===================================================================
    //  The daily series — zero-filling, ordering, and the window edges
    // ===================================================================

    /**
     * QUIET DAYS ARE PRESENT WITH ZERO, not absent.
     *
     * Three orders today and one three days ago, over a seven-day window: the
     * days between must be zeroes. If absent days were simply omitted, a chart
     * would plot two points next to each other and draw a line implying trade
     * fell from 3 to 1 overnight, when in fact nothing sold for two days.
     */
    @Test
    void daysWithNoOrdersAppearWithZeroRatherThanBeingOmitted() throws Exception {
        Instant today = todayIn(ZoneId.of(HANOI));

        insertOrder(alice, "PENDING", today);
        insertOrder(alice, "PENDING", today);
        insertOrder(alice, "PAID", today);
        insertOrder(alice, "PAID", daysAgo(3));

        mvc.perform(get(SUMMARY).param("days", "7").param("zone", HANOI)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ordersPerDay.length()").value(7))
            // Oldest first, so today is the last entry and three days ago is [3].
            .andExpect(jsonPath("$.ordersPerDay[6].count").value(3))
            .andExpect(jsonPath("$.ordersPerDay[3].count").value(1))
            .andExpect(jsonPath("$.ordersPerDay[4].count").value(0))
            .andExpect(jsonPath("$.ordersPerDay[5].count").value(0));
    }

    /**
     * OLDEST FIRST, AND THE DATES ARE CONSECUTIVE.
     *
     * The chart draws left to right in array order, so a reversed or gapped
     * series produces a chart that is wrong without being empty. Asserted on the
     * dates themselves rather than on the counts, because a window of all-zero
     * days would satisfy any ordering.
     */
    @Test
    void theSeriesRunsOldestFirstAndEndsOnTheViewersToday() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of(HANOI));

        mvc.perform(get(SUMMARY).param("days", "4").param("zone", HANOI)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ordersPerDay[0].date").value(today.minusDays(3).toString()))
            .andExpect(jsonPath("$.ordersPerDay[1].date").value(today.minusDays(2).toString()))
            .andExpect(jsonPath("$.ordersPerDay[2].date").value(today.minusDays(1).toString()))
            .andExpect(jsonPath("$.ordersPerDay[3].date").value(today.toString()));
    }

    /**
     * AN ORDER OLDER THAN THE WINDOW IS COUNTED IN totalOrders AND NOT IN THE
     * SERIES, and conflating the two is how a dashboard reports a week's trade as
     * lifetime volume — or the reverse.
     */
    @Test
    void totalOrdersIsLifetimeWhileTheSeriesIsOnlyTheWindow() throws Exception {
        insertOrder(alice, "DELIVERED", daysAgo(40));
        insertOrder(alice, "PENDING", todayIn(ZoneId.of(HANOI)));

        mvc.perform(get(SUMMARY).param("days", "7").param("zone", HANOI)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalOrders").value(2))
            // Only today's order falls in the window.
            .andExpect(jsonPath("$.ordersPerDay[6].count").value(1))
            .andExpect(jsonPath("$.ordersPerDay[0].count").value(0))
            // And the old one is still in the status counts, which are lifetime.
            .andExpect(jsonPath("$.countsByStatus.DELIVERED").value(1));
    }

    /**
     * THE WINDOW IS CLAMPED AND THE RESPONSE SAYS SO.
     *
     * Echoing windowDays back is the whole reason a clamp is acceptable here
     * rather than a 400: a client that asked for 500 can see it got 90, where a
     * silent clamp would have it label a 90-day chart "500 days".
     */
    @Test
    void anAbsurdWindowIsClampedAndTheResponseReportsWhatItGot() throws Exception {
        mvc.perform(get(SUMMARY).param("days", "500")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.windowDays").value(90))
            .andExpect(jsonPath("$.ordersPerDay.length()").value(90));

        mvc.perform(get(SUMMARY).param("days", "-3")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.windowDays").value(1))
            .andExpect(jsonPath("$.ordersPerDay.length()").value(1));
    }

    // ===================================================================
    //  The time zone — the half that is silently wrong by seven hours
    // ===================================================================

    /**
     * THE ZONE DECIDES WHICH DAY AN ORDER LANDS IN, and this is the test that
     * proves the parameter is doing anything at all.
     *
     * An order placed at 02:00 Hanoi time is 19:00 UTC on the PREVIOUS day.
     * Asked in Asia/Ho_Chi_Minh it belongs to today; asked in UTC it belongs to
     * yesterday. Nothing in this project configures a zone, so without the
     * parameter the answer would be whatever the container's default is — UTC in
     * CI and local time on a developer machine, which is the version that passes
     * everywhere and is wrong in production.
     *
     * The order is inserted at a FIXED wall-clock moment derived from Hanoi's
     * current date, not at "now minus N hours", because the whole point is that
     * the two zones disagree about which date it falls on.
     */
    @Test
    void theZoneParameterDecidesWhichDayAnOrderFallsIn() throws Exception {
        ZoneId hanoi = ZoneId.of(HANOI);
        LocalDate hanoiToday = LocalDate.now(hanoi);

        /*
         * THE EARLIER OF 02:00-IN-HANOI AND HALFWAY-THROUGH-TODAY, which is the
         * one moment that is guaranteed to be today in Hanoi, in the past, and
         * still yesterday in UTC — at every wall-clock time, with no skip.
         *
         * Hanoi is UTC+7 with no daylight saving, so its day starts at 17:00 UTC
         * the previous afternoon. Anything from 00:00 to 07:00 Hanoi time is
         * therefore yesterday in UTC. 02:00 sits in that band and is the natural
         * choice — except in the two hours after Hanoi's midnight, when 02:00 has
         * not happened yet; todayIn() covers that, and everything it can return
         * before 02:00 is also inside the band.
         */
        Instant earlyInHanoi = earliest(
            hanoiToday.atStartOfDay(hanoi).plus(2, ChronoUnit.HOURS).toInstant(),
            todayIn(hanoi));

        insertOrder(alice, "PENDING", earlyInHanoi);

        // In Hanoi: it is today, the last bucket of the window.
        mvc.perform(get(SUMMARY).param("days", "2").param("zone", HANOI)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ordersPerDay[1].date").value(hanoiToday.toString()))
            .andExpect(jsonPath("$.ordersPerDay[1].count").value(1));

        // In UTC: the same order, and the same request window, one day earlier.
        LocalDate utcDay = earlyInHanoi.atZone(ZoneId.of("UTC")).toLocalDate();
        mvc.perform(get(SUMMARY).param("days", "2").param("zone", "UTC")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ordersPerDay[?(@.date == '" + utcDay + "')].count").value(1));
    }

    /**
     * AN UNKNOWN ZONE IS A 400 NAMING IT, not a 500.
     *
     * The zone reaches PostgreSQL inside `AT TIME ZONE`, where an unknown id is
     * a database error and therefore an unhandled exception. ZoneId.of runs
     * first for that reason, which also means the value is validated before it
     * is bound.
     */
    @Test
    void anUnknownTimeZoneIsRejectedBeforeItReachesTheDatabase() throws Exception {
        mvc.perform(get(SUMMARY).param("zone", "Mars/Olympus_Mons")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("UNKNOWN_TIME_ZONE"))
            .andExpect(jsonPath("$.message").value(
                org.hamcrest.Matchers.containsString("Mars/Olympus_Mons")));
    }

    /** A blank zone falls back to UTC rather than failing the request. */
    @Test
    void aBlankZoneFallsBackToUtc() throws Exception {
        mvc.perform(get(SUMMARY).param("zone", "  ")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.zone").value("UTC"));
    }

    // ===================================================================
    //  Routing and authorization
    // ===================================================================

    /**
     * /summary RESOLVES TO THIS ENDPOINT AND NOT TO /{orderId}.
     *
     * Both patterns match the request. Spring MVC's comparator prefers the
     * literal segment, so this passes — and it is worth asserting rather than
     * trusting, because if the template ever won, "summary" would be converted
     * to a UUID and the page would get a 400 with a message about a malformed
     * identifier. v11.23 records the opposite rule in Spring Cloud Gateway,
     * where declaration order decides, so "the framework sorts it out" is not a
     * safe assumption across this codebase.
     *
     * Asserted by the SHAPE of the body: a 200 proves nothing on its own, since
     * a UUID-shaped 404 would also be a documented outcome. countsByStatus
     * exists only on the stats response.
     */
    @Test
    void theLiteralSummaryPathWinsOverTheOrderIdTemplate() throws Exception {
        mvc.perform(get(SUMMARY)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.countsByStatus").exists())
            .andExpect(jsonPath("$.orderNumber").doesNotExist());
    }

    /**
     * order:update IS NOT order:read. A count is strictly less than the rows it
     * counts, so the permission must be the same one the search behind it needs
     * — and @PreAuthorize is per-method, so a new endpoint on this controller
     * gets no authority by inheritance.
     */
    @Test
    void theWrongPermissionIsRefused() throws Exception {
        mvc.perform(get(SUMMARY)
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isForbidden());
    }

    /** No token at all. The internal chain challenges rather than answering. */
    @Test
    void anAnonymousRequestIsRefused() throws Exception {
        mvc.perform(get(SUMMARY))
            .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------- helpers

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static Instant daysAgo(int days) {
        return Instant.now().minus(days, ChronoUnit.DAYS);
    }

    private static Instant hoursAgo(int hours) {
        return Instant.now().minus(hours, ChronoUnit.HOURS);
    }

    /**
     * A moment that is certainly TODAY in `zone` and certainly in the past.
     *
     * THIS CLASS FIRST USED `hoursAgo(1)` FOR "TODAY" AND IT WAS WRONG — a
     * failure worth keeping, because it passed for five hours and then did not.
     * The suite ran green at 23:21 Hanoi time and red at 02:32, when
     * `hoursAgo(3)` had become 23:32 YESTERDAY and one of three orders expected
     * in today's bucket was in the previous one. "N hours ago" is not "today";
     * it is "today" only when the day is at least N hours old.
     *
     * Caught by a break probe's sanity check — the step that verifies the
     * verifier passes on a clean tree before trusting any verdict — which is the
     * second time that check has found a real defect rather than a probe
     * artifact (v11.42 was the first).
     *
     * Halfway between the start of today in `zone` and now, so it moves with the
     * clock and cannot drift out of the day at either end. At exactly midnight
     * it returns the start of the day, which is inside the window because the
     * lower bound is inclusive.
     */
    private static Instant todayIn(ZoneId zone) {
        Instant startOfDay = LocalDate.now(zone).atStartOfDay(zone).toInstant();
        long elapsed = Instant.now().toEpochMilli() - startOfDay.toEpochMilli();

        return startOfDay.plusMillis(Math.max(elapsed / 2, 0));
    }

    private static Instant earliest(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }

    /**
     * An order row, inserted directly.
     *
     * NO ITEMS, deliberately — nothing this endpoint reads touches order_items,
     * and inserting lines would imply the aggregates depend on them.
     *
     * WHICH MOMENT TO PASS DEPENDS ON WHAT THE TEST ASSERTS, and the distinction
     * is the one this class got wrong first. A test that only counts orders can
     * use `hoursAgo` freely. A test that asserts WHICH DAY BUCKET an order lands
     * in must use `todayIn(zone)` — see its comment. `now()` is wrong for both:
     * the window's upper bound is exclusive, so an order placed exactly now sits
     * on it and a clock tick between the insert and the query decides the
     * result.
     */
    private UUID insertOrder(UUID customerId, String status, Instant placedAt) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);

        jdbc.update("""
            INSERT INTO orders (
                id, order_number, idempotency_key, customer_id,
                customer_email, customer_name, status, payment_method, currency,
                subtotal_amount, shipping_amount, discount_amount, total_amount,
                shipping_recipient_name, shipping_phone, shipping_line1,
                shipping_ward_name, shipping_province_name, shipping_country_name,
                placed_at)
            VALUES (?, ?, ?, ?, ?, 'Probe Customer', ?, 'COD', 'VND',
                    125.0000, 0.0000, 0.0000, 125.0000,
                    'Probe Recipient', '0900000000', '1 Probe Street',
                    'Probe Ward', 'Probe Province', 'Vietnam', ?)
            """,
            id,
            "MS-S-" + suffix,
            "key-" + suffix,
            customerId,
            "probe@example.invalid",
            status,
            java.sql.Timestamp.from(placedAt));

        return id;
    }
}
