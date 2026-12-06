package com.ministore.payment.repository;

import com.ministore.payment.domain.PayPalWebhookEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * TASK-106. The primary key does the deduplicating; see the entity.
 */
public interface PayPalWebhookEventRepository extends JpaRepository<PayPalWebhookEvent, String> {

    /**
     * Claim an event id, returning 1 if this call claimed it and 0 if it was
     * already taken.
     *
     * ---------------------------------------------------------------------
     * ON CONFLICT DO NOTHING, BECAUSE THE TWO OBVIOUS ALTERNATIVES BOTH FAIL.
     * ---------------------------------------------------------------------
     * **`save()` is an UPDATE here.** The id is assigned rather than
     * generated, so Spring Data cannot tell a new entity from an existing one,
     * issues a SELECT, finds the row and calls `merge()`. No violation, no
     * exception, and the caller walks on to apply the event twice. That is
     * what this repository did on its first run.
     *
     * **Letting the constraint throw does not work either.** Making the insert
     * a real `persist()` does raise `DataIntegrityViolationException` on a
     * duplicate — but the surrounding transaction is already marked
     * rollback-only by then, so catching it and returning normally fails at
     * commit with `UnexpectedRollbackException`. The endpoint answers 500, and
     * **PayPal retries a 500**, so a duplicate would become an infinite
     * redelivery loop. That is strictly worse than the bug it was fixing.
     *
     * `ON CONFLICT DO NOTHING` asks the database the question directly: it is
     * atomic against concurrent retries, raises nothing, and leaves the
     * transaction usable. The return value is the answer.
     *
     * Native because JPQL has no way to express it.
     */
    @Modifying
    @Query(value = """
        INSERT INTO paypal_webhook_events
            (event_id, event_type, resource_id, handled, payload, received_at)
        VALUES (:eventId, :eventType, :resourceId, :handled, CAST(:payload AS jsonb), now())
        ON CONFLICT (event_id) DO NOTHING
        """, nativeQuery = true)
    int claim(@Param("eventId") String eventId,
              @Param("eventType") String eventType,
              @Param("resourceId") String resourceId,
              @Param("handled") boolean handled,
              @Param("payload") String payload);
}
