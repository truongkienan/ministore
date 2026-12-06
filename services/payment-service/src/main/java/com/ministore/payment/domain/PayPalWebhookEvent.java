package com.ministore.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * A webhook PayPal delivered, kept so it is never acted on twice — TASK-106.
 *
 * THE ID IS PAYPAL'S, which is the whole deduplication mechanism: inserting
 * the row is what makes delivery exactly-once, because a redelivery violates
 * the primary key and the handler stops before touching a payment. See the
 * migration's comment for why a "have I seen this?" SELECT would not do.
 *
 * ---------------------------------------------------------------------------
 * ROWS ARE WRITTEN BY `PayPalWebhookEventRepository.claim`, NOT BY `save()`.
 * ---------------------------------------------------------------------------
 * This entity exists to READ them. Writing goes through a native
 * `ON CONFLICT DO NOTHING`, and the repository explains why at length — the
 * short version is that both JPA routes fail:
 * `save()` silently UPDATES, because the id is assigned rather than generated
 * so Spring Data cannot tell a new row from an existing one; and forcing a
 * real insert makes the duplicate throw inside a transaction already marked
 * rollback-only, which turns a routine redelivery into a 500 that PayPal
 * retries forever.
 *
 * That is not hypothetical. It is what this class did on its first run, and
 * `PayPalWebhookApiTest.aRedeliveredWebhookIsAcknowledgedWithoutActingTwice`
 * caught it: the redelivery answered APPLIED where it had to answer DUPLICATE.
 * The payment happened to survive, because `Payment.completeCapture` returns
 * false when already CAPTURED — but that is the in-process guard doing the
 * work the DATABASE was supposed to do, and it does not hold across two
 * instances handling PayPal's concurrent retries.
 *
 * Nothing updates a webhook event either way: `handled` is decided before the
 * insert and never revised.
 */
@Entity
@Table(name = "paypal_webhook_events")
public class PayPalWebhookEvent {

    @Id
    @Column(name = "event_id", nullable = false, updatable = false, length = 100)
    private String eventId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 100)
    private String eventType;

    @Column(name = "resource_id", updatable = false, length = 100)
    private String resourceId;

    @Column(nullable = false)
    private boolean handled;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false, columnDefinition = "jsonb")
    private String payload;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    protected PayPalWebhookEvent() {
        // required by JPA
    }

    public PayPalWebhookEvent(String eventId, String eventType, String resourceId,
                              boolean handled, String payload) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.resourceId = resourceId;
        this.handled = handled;
        this.payload = payload;
        this.receivedAt = Instant.now();
    }

    public String getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getResourceId() {
        return resourceId;
    }

    public boolean isHandled() {
        return handled;
    }

    public String getPayload() {
        return payload;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }
}
