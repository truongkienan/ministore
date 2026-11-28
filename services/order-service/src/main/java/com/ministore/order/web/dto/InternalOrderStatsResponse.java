package com.ministore.order.web.dto;

import com.ministore.order.domain.OrderStatus;

import java.util.List;
import java.util.Map;

/**
 * The dashboard home page's order figures — TASK-204.
 *
 * WHY THIS ENDPOINT EXISTS AT ALL, because v11.55 decided the opposite for the
 * stat cards and the two decisions have to be read together.
 *
 * That audit found no service exposes a summary endpoint, and concluded the four
 * stat cards should be composed from the existing list endpoints with `size=1`,
 * reading `totalElements` — four filtered queries rather than four new
 * endpoints. It recorded a reversal trigger in the same breath: "a figure no
 * list endpoint can express — a sum of revenue, A GROUPED SERIES — needs a real
 * endpoint, and GET /api/v1/internal/orders/summary is where it goes."
 *
 * The two charts are grouped series, so the trigger fires. Simulating a GROUP BY
 * from the browser means one COUNT(*) request per bucket: a week of daily
 * figures plus eight statuses is fifteen round trips to produce two SQL
 * statements' worth of answer, and the per-day half cannot be done any other way
 * — InternalOrderService caps `size` at 100, so bucketing a fetched page
 * client-side would silently truncate and draw a chart that is simply wrong
 * above a hundred orders in the window.
 *
 * So this is one endpoint, and the stat cards still compose: `ordersToday` is
 * the last point of the series and `awaitingPayment` is the PENDING entry of the
 * status map, neither costing a request of its own. The stock and product counts
 * stay composed from inventory-service and catalog-service, exactly as the audit
 * decided, because a single figure from an existing filtered endpoint is not
 * what the trigger describes.
 *
 * THERE IS NO REVENUE FIGURE HERE, and its absence is a decision rather than an
 * omission. The template's bar chart was revenue by month; this project cannot
 * express that as one number. Currency is a per-variant attribute (Q-007,
 * TASK-196), a cart adopts its first item's and refuses mixed, and
 * `orders.currency` inherits from the cart — so the orders table holds amounts
 * in whatever currencies have been sold, and summing them would produce a figure
 * in no currency at all. A revenue chart would have to be per-currency, which is
 * a product question nobody has asked. Counts are currency-free.
 *
 * @param countsByStatus every one of the eight statuses, zero-filled. A status
 *                       with no orders is present with 0 rather than absent, so
 *                       the chart's bars do not reorder themselves as trade
 *                       moves between states.
 * @param ordersPerDay   one entry per day of the window, oldest first, also
 *                       zero-filled. See DailyOrderCount.
 * @param totalOrders    every order ever placed, all statuses. Not the window's
 *                       total — that is the sum of ordersPerDay, and conflating
 *                       the two is how a dashboard reports a week's trade as
 *                       lifetime volume.
 * @param windowDays     how many days ordersPerDay covers, echoed back because
 *                       the request's `days` is clamped and a client that asked
 *                       for 500 needs to know it got 90.
 * @param zone           the IANA zone the days were cut in, echoed back for the
 *                       same reason: the default is the server's idea of UTC and
 *                       a caller that omitted it should be able to see that.
 */
public record InternalOrderStatsResponse(Map<OrderStatus, Long> countsByStatus,
                                         List<DailyOrderCount> ordersPerDay,
                                         long totalOrders,
                                         int windowDays,
                                         String zone) {
}
