package com.ministore.notification.event;

import com.ministore.notification.config.KafkaConfig;
import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationType;
import com.ministore.notification.repository.NotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Domain events become notifications, exactly once — TASK-113.
 *
 * ---------------------------------------------------------------------------
 * IDEMPOTENCY IS A UNIQUE INDEX PLUS A CAUGHT DUPLICATE, AND THAT IS A SECOND
 * IDIOM FOR THIS PROJECT.
 * ---------------------------------------------------------------------------
 * Every other guard in this system is a PostgreSQL unique or partial index
 * inside a transaction, and v11.43 predicted this task would need a different
 * shape. It does: Mongo has no transaction here to roll back, so the write
 * either succeeds or raises `DuplicateKeyException` on `sourceEventId`, and
 * catching that IS the deduplication.
 *
 * **The index is created by `MongoIndexConfig` at startup**, which this task
 * also added — before it, the unique index existed only in the Mongo init
 * script (which runs once, on an empty data directory) and in a test's own
 * setup. A deployment onto fresh storage would have written a duplicate
 * notification per redelivery with nothing failing.
 *
 * ---------------------------------------------------------------------------
 * THE EVENT ID IS THE KEY, NOT THE ORDER OR THE PAYMENT.
 * ---------------------------------------------------------------------------
 * `EventEnvelope.eventId` is the outbox row's id, so a redelivery of the same
 * row carries the same value and collides. Keying on `orderId` instead would
 * be wrong in the other direction: one order legitimately produces an
 * `OrderCreated`, an `OrderConfirmed`, an `OrderShipped` and an
 * `OrderDelivered`, and a customer should hear about all four.
 *
 * TASK-097 found the matching trap from the other side — the same order can
 * arrive under a DIFFERENT eventId — which is why payment-service derives its
 * key from the order. Here the opposite is wanted: this service deduplicates
 * DELIVERIES, not business facts.
 *
 * ---------------------------------------------------------------------------
 * AN UNKNOWN EVENT TYPE IS IGNORED, NOT AN ERROR.
 * ---------------------------------------------------------------------------
 * Both topics carry types this service has no notification for —
 * `OrderPaid`, `PaymentRefunded`, and whatever later phases add. Throwing
 * would send them to the DLT and page someone about an event working exactly
 * as designed.
 */
@Component
public class DomainEventListener {

    private static final Logger log = LoggerFactory.getLogger(DomainEventListener.class);

    /**
     * The seven types TASK-113 names, mapped from their event names.
     *
     * A map rather than a switch so the set is one readable thing: these are
     * the events the task lists, and anything absent is ignored by
     * construction rather than by a `default` branch someone has to notice.
     */
    private static final Map<String, NotificationType> HANDLED = Map.of(
        "OrderCreated", NotificationType.ORDER_CREATED,
        "OrderConfirmed", NotificationType.ORDER_CONFIRMED,
        "OrderCancelled", NotificationType.ORDER_CANCELLED,
        "OrderShipped", NotificationType.ORDER_SHIPPED,
        "OrderDelivered", NotificationType.ORDER_DELIVERED,
        "PaymentSucceeded", NotificationType.PAYMENT_SUCCEEDED,
        "PaymentFailed", NotificationType.PAYMENT_FAILED);

    private final NotificationRepository notifications;
    private final NotificationRenderer renderer;
    private final ObjectMapper json = new ObjectMapper();

    public DomainEventListener(NotificationRepository notifications,
                               NotificationRenderer renderer) {
        this.notifications = notifications;
        this.renderer = renderer;
    }

    @KafkaListener(topics = KafkaConfig.ORDER_EVENTS, groupId = KafkaConfig.ORDER_EVENTS_GROUP)
    public void onOrderEvent(String message) {
        consume(message, KafkaConfig.ORDER_EVENTS);
    }

    @KafkaListener(topics = KafkaConfig.PAYMENT_EVENTS,
        groupId = KafkaConfig.PAYMENT_EVENTS_GROUP)
    public void onPaymentEvent(String message) {
        consume(message, KafkaConfig.PAYMENT_EVENTS);
    }

    /**
     * NOT @Transactional, and that is not an oversight.
     *
     * There is one write. A transaction would add nothing and would make the
     * `DuplicateKeyException` harder to handle, because Spring would mark it
     * rollback-only — the trap v11.80 hit in payment-service, where catching a
     * constraint violation inside a transaction still failed at commit.
     */
    void consume(String message, String topic) {
        JsonNode envelope;
        try {
            envelope = json.readTree(message);
        } catch (RuntimeException e) {
            /*
             * Rethrown so the error handler parks it on the DLT. A message
             * this service cannot parse is genuinely wrong, unlike one it
             * simply has no notification for.
             */
            log.error("Unparseable message on {}", topic);
            throw e;
        }

        String eventType = text(envelope, "eventType");
        NotificationType type = eventType == null ? null : HANDLED.get(eventType);

        if (type == null) {
            log.debug("Ignoring {} on {}; this service has no notification for it",
                eventType, topic);
            return;
        }

        UUID eventId = uuid(envelope, "eventId");
        if (eventId == null) {
            log.error("A {} on {} carries no eventId, so it cannot be deduplicated",
                eventType, topic);
            throw new IllegalArgumentException("Event has no eventId");
        }

        JsonNode payload = payloadOf(envelope);
        UUID customerId = uuid(payload, "customerId");
        if (customerId == null) {
            log.warn("A {} ({}) names no customer; nobody to notify", eventType, eventId);
            return;
        }

        Notification notification = renderer.render(type, eventId, customerId, payload);

        try {
            notifications.save(notification);
            log.info("Recorded {} notification {} for customer {} from event {}",
                type, notification.getId(), customerId, eventId);

        } catch (DuplicateKeyException redelivered) {
            /*
             * THE UNIQUE INDEX ON sourceEventId DID ITS JOB. Kafka is
             * at-least-once, so this is a routine occurrence rather than a
             * fault — swallowed, so the offset commits and the broker stops
             * resending.
             */
            log.info("Event {} ({}) was already turned into a notification; ignoring "
                + "the redelivery", eventId, eventType);
        }
    }

    /**
     * The payload, which `EventEnvelope` carries as RAW JSON.
     *
     * `@JsonRawValue` on the producer side means it is embedded as a nested
     * object, not as a string — so this reads a node rather than parsing a
     * second time. Treating it as a string yields a `JsonNode` of type string
     * whose every field lookup returns null, which looks exactly like an event
     * with no customer.
     */
    private static JsonNode payloadOf(JsonNode envelope) {
        JsonNode payload = envelope.get("payload");
        return payload == null || !payload.isObject()
            ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode()
            : payload;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isString() && !value.asString().isBlank()
            ? value.asString()
            : null;
    }

    private static UUID uuid(JsonNode node, String field) {
        return Optional.ofNullable(text(node, field))
            .flatMap(raw -> {
                try {
                    return Optional.of(UUID.fromString(raw));
                } catch (IllegalArgumentException malformed) {
                    return Optional.empty();
                }
            })
            .orElse(null);
    }
}
