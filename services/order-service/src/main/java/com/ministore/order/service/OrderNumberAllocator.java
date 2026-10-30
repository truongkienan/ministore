package com.ministore.order.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * Allocates the human-readable order number, TASK-090's design finally wired up.
 *
 * TASK-090 created order_number_sequence and proved this statement by hand —
 * two identical calls returning 1 then 2 — but nothing in the codebase called
 * it until now.
 *
 * JdbcTemplate rather than a JPA repository, deliberately. There is nothing here
 * for JPA to manage: the point is ONE atomic statement whose RETURNING value is
 * the allocated number. A JPA entity would mean loading the row, incrementing a
 * field and flushing, which is exactly the read-then-write this avoids. And a
 * Spring Data @Modifying @Query returns the UPDATE COUNT, not the RETURNING
 * value, so that route would have silently handed back 1 every time —
 * indistinguishable from a correct first allocation.
 */
@Component
public class OrderNumberAllocator {

    private static final String ALLOCATE = """
        INSERT INTO order_number_sequence (sequence_date, last_value)
        VALUES (?, 1)
        ON CONFLICT (sequence_date) DO UPDATE
          SET last_value = order_number_sequence.last_value + 1, updated_at = now()
        RETURNING last_value
        """;

    private final JdbcTemplate jdbc;

    public OrderNumberAllocator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The next number for today, as MS-YYYYMMDD-NNNN.
     *
     * MUST be called inside the order's own transaction. That is what makes a
     * rolled-back order give its number back rather than leaving a gap — and it
     * is also what serialises concurrent callers: they contend on the one row
     * for today's date, and each receives a distinct value.
     *
     * UTC, so the day boundary does not move with the server's locale. The
     * number is an identifier, not a local-time display.
     */
    public String allocate() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        Integer sequence = jdbc.queryForObject(ALLOCATE, Integer.class, today);

        if (sequence == null) {
            // Unreachable: the statement either returns a row or throws.
            // Guarded because the alternative is an NPE while unboxing, which
            // would surface as a 500 with no indication of where it came from.
            throw new IllegalStateException("order_number_sequence returned no value");
        }

        return "MS-%s-%04d".formatted(
            today.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE), sequence);
    }
}
