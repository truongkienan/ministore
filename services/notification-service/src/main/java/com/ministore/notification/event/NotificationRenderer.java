package com.ministore.notification.event;

import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationChannel;
import com.ministore.notification.domain.NotificationType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Turning an event into something a customer can read — TASK-113.
 *
 * ---------------------------------------------------------------------------
 * IN_APP ONLY, DELIBERATELY, BECAUSE THERE IS NO EMAIL ADDRESS TO SEND TO.
 * ---------------------------------------------------------------------------
 * `Notification.Recipient` holds an email, and **no event on either topic
 * carries one**: `OrderCreated` and `PaymentSucceeded` name a `customerId` and
 * nothing more. Fetching the address would mean calling customer-service from
 * a Kafka consumer, which couples delivery of a notification to the
 * availability of another service and is a decision belonging to **TASK-114**,
 * the email channel.
 *
 * So every notification here is IN_APP, which needs no address — and
 * `Notification`'s constructor marks IN_APP as SENT immediately, because for
 * an in-app message being recorded IS being delivered. TASK-114 adds the EMAIL
 * channel and whatever it decides about looking addresses up.
 *
 * ---------------------------------------------------------------------------
 * THE WHOLE PAYLOAD IS KEPT ALONGSIDE THE RENDERED TEXT.
 * ---------------------------------------------------------------------------
 * `renderedSubject` and `renderedBody` are what the customer sees; `payload`
 * is what it was built from. Keeping both means a wording change can be
 * applied to old notifications, and a question about what the event actually
 * said has an answer that does not involve re-reading Kafka — by which time
 * the retention window has very likely closed.
 *
 * ---------------------------------------------------------------------------
 * AMOUNTS ARE PRINTED AS THEY ARRIVED.
 * ---------------------------------------------------------------------------
 * `kafka-events.md` sends them as decimal STRINGS precisely because JSON
 * numbers cannot represent money exactly. Parsing one into a double to format
 * it would undo that in the one place a customer reads the figure. They are
 * concatenated as given, with the currency beside them — which is also why
 * currency travels with the amount everywhere in this system.
 */
@Component
public class NotificationRenderer {

    /**
     * Build the notification, unsaved.
     *
     * The caller saves it, so the duplicate-key catch stays next to the
     * listener's idempotency comment rather than being buried here.
     */
    public Notification render(NotificationType type, UUID eventId, UUID customerId,
                               JsonNode payload) {

        String orderNumber = string(payload, "orderNumber");
        String subject = subjectFor(type, orderNumber);
        String body = bodyFor(type, orderNumber, payload);

        return new Notification(
            UUID.randomUUID(),
            customerId,
            NotificationChannel.IN_APP,
            type,
            // No email address on any event; see the class comment.
            null,
            asMap(payload),
            subject,
            body,
            eventId,
            Instant.now());
    }

    private static String subjectFor(NotificationType type, String orderNumber) {
        String order = orderNumber == null ? "your order" : "order " + orderNumber;

        return switch (type) {
            case ORDER_CREATED -> "We have received " + order;
            case ORDER_CONFIRMED -> "We are preparing " + order;
            case ORDER_CANCELLED -> "Your order was cancelled";
            case ORDER_SHIPPED -> "Your order is on its way";
            case ORDER_DELIVERED -> "Your order has been delivered";
            case PAYMENT_SUCCEEDED -> "Payment received";
            case PAYMENT_FAILED -> "There was a problem with your payment";
        };
    }

    private static String bodyFor(NotificationType type, String orderNumber,
                                  JsonNode payload) {
        String order = orderNumber == null ? "Your order" : "Order " + orderNumber;
        String money = money(payload);

        return switch (type) {
            case ORDER_CREATED -> order + " has been received and is awaiting confirmation.";
            case ORDER_CONFIRMED -> order + " has been confirmed and is being prepared.";
            case ORDER_CANCELLED -> order + " has been cancelled. Any payment taken will "
                + "be returned.";
            case ORDER_SHIPPED -> order + " has been despatched.";
            case ORDER_DELIVERED -> order + " has been delivered. Thank you for shopping "
                + "with us.";
            case PAYMENT_SUCCEEDED -> money == null
                ? "We have received your payment for " + order.toLowerCase() + "."
                : "We have received your payment of " + money + " for "
                    + order.toLowerCase() + ".";
            /*
             * The reason is deliberately NOT included. PayPal's codes are for
             * operators, and "INSTRUMENT_DECLINED" tells a customer nothing
             * they can act on while sounding like an accusation. The action
             * they can take is to try again.
             */
            case PAYMENT_FAILED -> "We could not take payment for " + order.toLowerCase()
                + ". Please try again, or use a different payment method.";
        };
    }

    /** `125.5000 USD`, or null when the event carries no amount. */
    private static String money(JsonNode payload) {
        String amount = string(payload, "amount");
        String currency = string(payload, "currency");

        if (amount == null) {
            return null;
        }
        // Currency travels with the amount; an amount alone is not money.
        return currency == null ? null : amount + " " + currency;
    }

    private static String string(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isString() && !value.asString().isBlank()
            ? value.asString()
            : null;
    }

    /**
     * The payload as a map, for the `payload` field.
     *
     * Top-level fields only, each as a string. The collection's recorded
     * schema types it `Map<String, Object>`, and flattening scalars keeps it
     * readable in `mongosh`; no event on either topic has a nested payload
     * today, and the one that does can revisit this.
     */
    private static Map<String, Object> asMap(JsonNode payload) {
        Map<String, Object> fields = new LinkedHashMap<>();
        payload.propertyStream().forEach(entry -> {
            JsonNode value = entry.getValue();
            if (value != null && !value.isNull() && !value.isObject() && !value.isArray()) {
                fields.put(entry.getKey(), value.asString());
            }
        });
        return fields;
    }
}
