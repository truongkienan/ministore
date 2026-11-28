package com.ministore.order.web.dto;

import java.time.LocalDate;

/**
 * One day of the dashboard's order history — TASK-204.
 *
 * A LocalDate rather than an Instant, because this is a calendar day in the
 * viewer's time zone and not a moment: "2026-11-28" is the label on a bar, and
 * attaching 00:00:00Z to it would invite a client to re-interpret it in some
 * other zone and shift the whole series by a day.
 *
 * The series is ZERO-FILLED by the service, so a day on which nothing was
 * ordered appears here with count 0 rather than being absent. A chart that
 * simply omits quiet days draws a line whose x-axis silently compresses — six
 * points spread evenly across a fortnight — which reads as steady trade during a
 * week when nothing sold at all.
 */
public record DailyOrderCount(LocalDate date, long count) {
}
