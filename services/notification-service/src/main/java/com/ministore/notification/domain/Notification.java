package com.ministore.notification.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * One notification — TASK-112, implementing the collection
 * `database-design.md` has specified since TASK-006.
 *
 * =========================================================================
 * NO @Indexed ANNOTATIONS, AND THEIR ABSENCE IS DELIBERATE.
 * =========================================================================
 * The three indexes are created by
 * `infra/mongo/init/01-create-user-and-indexes.js` when the container's data
 * directory is first initialised. Spring Data MongoDB's `auto-index-creation`
 * has defaulted to FALSE since 3.0, so `@Indexed` here would be read by nobody
 * — an annotation that compiles, documents an intention, and creates nothing.
 * That is this project's most expensive defect shape, and it has appeared often
 * enough to be worth refusing on sight.
 *
 * THE "TWO WRITERS" HAZARD NEEDS BOTH HALVES, which a break probe made precise:
 * turning `auto-index-creation` on, by itself, changes NOTHING here and failed
 * no test — because with no `@Indexed` anywhere there is nothing for it to
 * create. The risk is the COMBINATION of that flag and an annotation, where the
 * application and the init script would each define the indexes and whichever
 * ran first would silently win. Keeping the annotations out is what makes the
 * flag's value irrelevant; an earlier version of this comment claimed the flag
 * alone was harmful, which overstated it.
 *
 * So the indexes are asserted against the running server in
 * `NotificationDocumentTest` instead, which is the only check that can fail for
 * the right reason.
 *
 * =========================================================================
 * NOTHING HERE IS ENFORCED BY THE DATABASE.
 * =========================================================================
 * `database-design.md`: "MongoDB stores documents in collections, so there are
 * no columns, constraints, or foreign keys — the shape is enforced by the
 * application." Every other entity in this project leans on NOT NULL, a CHECK
 * or an FK; this one has exactly one server-side guarantee, the unique index on
 * `sourceEventId`. A field left null here is a null in the collection, and the
 * first thing to notice is a reader failing on it.
 *
 * =========================================================================
 * `readAt` IS THE ONE FIELD NOT IN THE RECORDED SCHEMA.
 * =========================================================================
 * TASK-112's description asks for a "read flag" and the recorded document has
 * none — it is email-shaped throughout: `status`, `attempts`, `lastError`,
 * `sentAt`, `renderedSubject`, `recipient`. But TASK-115 requires "unread
 * count, mark one as read, mark all as read", so the field is needed and its
 * absence would have surfaced only when that task ran, behind Q-007, against a
 * schema that looked complete.
 *
 * A TIMESTAMP RATHER THAN A BOOLEAN, because "when" answers "whether" and a
 * boolean does not answer "when". Unread is `readAt == null`.
 *
 * AND IT IS NOT `status`. Conflating them breaks both directions: a FAILED
 * email would read as unread forever, and marking an in-app notification read
 * would tell TASK-114's retry worker that a delivery had succeeded.
 */
@Document(collection = "notifications")
public class Notification {

    /**
     * A UUID, not an ObjectId.
     *
     * `database-design.md` writes `"_id": "UUID"`, and the project's other ten
     * services use UUID identifiers throughout — order ids, customer ids,
     * variant ids all cross service boundaries as UUIDs. An ObjectId here would
     * be the only identifier in the system a client could not compare with any
     * other, and TASK-115's "mark one as read" puts this id in a URL.
     */
    @Id
    private UUID id;

    /** The recipient. Indexed with `createdAt` for the customer's list. */
    private UUID customerId;

    private NotificationChannel channel;

    private NotificationType type;

    /** DELIVERY state. Read state is `readAt`. */
    private NotificationStatus status;

    /**
     * Denormalised ON PURPOSE, and this is the one place a comment is owed.
     *
     * The email address and name are COPIED here rather than read from
     * customer-service when the email is sent. Two reasons, and neither is
     * convenience: this service must not make a synchronous call to another
     * service to deliver an asynchronous notification, and an email should be
     * addressed to whoever the customer was WHEN THE EVENT HAPPENED. A customer
     * who changes their address after an order ships should not retroactively
     * change where that shipping notice went.
     */
    private Recipient recipient;

    /**
     * The part that varies, and the only reason this is a document store.
     *
     * `database-design.md`: "an order confirmation carries line items and a
     * total, a shipping notice carries a tracking number, a payment failure
     * carries a reason. Nothing joins against it."
     *
     * A Map, not a typed class per notification type. Seven types with seven
     * payload classes would be seven classes to keep in step with seven event
     * schemas owned by other services — and TASK-113 renders this into
     * `renderedSubject` and `renderedBody` at write time, so nothing downstream
     * reads individual keys. Typing it would buy safety for a consumer that
     * does not exist.
     */
    private Map<String, Object> payload;

    private String renderedSubject;

    private String renderedBody;

    /** Delivery attempts. The retry worker's counter; TASK-114 increments it. */
    private int attempts;

    /** Why the last attempt failed, or null. */
    private String lastError;

    /**
     * The envelope's `eventId` — the idempotency key, and the ONE thing this
     * collection enforces server-side.
     *
     * `kafka-events.md`: "The producing service's `outbox_events.id`. **This is
     * the idempotency key.**" A unique index on this field is THE SAME PATTERN
     * `inventory_transactions` and `audit_logs.source_event_id` use; only the
     * mechanism differs, a duplicate-key error rather than a constraint
     * violation inside a transaction. v11.44 corrects v11.43 for calling it a
     * second idiom.
     *
     * `@Field` names it explicitly because the init script's index is on
     * `sourceEventId`: if the Java field were ever renamed, a default mapping
     * would move the document key away from the indexed one and the UNIQUE
     * GUARANTEE WOULD SILENTLY STOP APPLYING — inserts would all succeed and
     * duplicates would accumulate.
     */
    @Field("sourceEventId")
    private UUID sourceEventId;

    private Instant createdAt;

    /** When delivery completed, or null. Not read state. */
    private Instant sentAt;

    /**
     * When the customer read it, or null. UNREAD IS NULL.
     *
     * Not in the schema TASK-006 recorded; added by TASK-112 because TASK-115
     * cannot be built without it. See the class comment.
     */
    private Instant readAt;

    /** Spring Data needs a no-arg constructor to materialise a document. */
    protected Notification() {
    }

    /**
     * The only way to build one, and it takes everything the write path knows.
     *
     * `status` is derived rather than passed: an IN_APP notification exists to
     * be read and is therefore SENT the moment it is created, while an EMAIL is
     * a job that has not run. Letting a caller pass SENT for an email that was
     * never sent is the kind of mistake a constructor can prevent.
     */
    public Notification(UUID id, UUID customerId, NotificationChannel channel,
                        NotificationType type, Recipient recipient,
                        Map<String, Object> payload, String renderedSubject,
                        String renderedBody, UUID sourceEventId, Instant createdAt) {
        this.id = id;
        this.customerId = customerId;
        this.channel = channel;
        this.type = type;
        this.recipient = recipient;
        this.payload = payload;
        this.renderedSubject = renderedSubject;
        this.renderedBody = renderedBody;
        this.sourceEventId = sourceEventId;
        this.createdAt = createdAt;
        this.status = channel == NotificationChannel.IN_APP
            ? NotificationStatus.SENT
            : NotificationStatus.PENDING;
        this.sentAt = channel == NotificationChannel.IN_APP ? createdAt : null;
        this.attempts = 0;
        this.readAt = null;
    }

    /**
     * IDEMPOTENT, so a second call from a double-tapped UI is a no-op rather
     * than a quietly moved timestamp. The first read is the one that counts.
     */
    public void markRead(Instant when) {
        if (this.readAt == null) {
            this.readAt = when;
        }
    }

    /**
     * Record where this was actually sent — TASK-114.
     *
     * Set at DELIVERY time, not at construction. No event on either topic
     * carries an email address, and looking one up inside the Kafka consumer
     * would couple consumption to customer-service being reachable — which is
     * exactly what "never blocking the consumer" rules out. So an EMAIL
     * notification is written with a null recipient and the worker fills it in
     * when it resolves the address.
     *
     * Write-once: a retry that re-resolves must not quietly change where a
     * message was sent, and an audit of "who was emailed" has to be answerable.
     */
    public void assignRecipient(Recipient to) {
        if (this.recipient == null) {
            this.recipient = to;
        }
    }

    /** Delivery succeeded. TASK-114's to call; recorded here beside `attempts`. */
    public void markSent(Instant when) {
        this.status = NotificationStatus.SENT;
        this.sentAt = when;
        this.lastError = null;
    }

    /** Delivery failed. `attempts` climbs so the worker can back off. */
    public void markFailed(String error) {
        this.status = NotificationStatus.FAILED;
        this.attempts += 1;
        this.lastError = error;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public NotificationChannel getChannel() {
        return channel;
    }

    public NotificationType getType() {
        return type;
    }

    public NotificationStatus getStatus() {
        return status;
    }

    public Recipient getRecipient() {
        return recipient;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }

    public String getRenderedSubject() {
        return renderedSubject;
    }

    public String getRenderedBody() {
        return renderedBody;
    }

    public int getAttempts() {
        return attempts;
    }

    public String getLastError() {
        return lastError;
    }

    public UUID getSourceEventId() {
        return sourceEventId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public Instant getReadAt() {
        return readAt;
    }

    public boolean isRead() {
        return readAt != null;
    }

    /** Who the email goes to, as it was when the event happened. */
    public record Recipient(String email, String name) {
    }
}
