package com.ministore.order.event;

import com.ministore.order.config.KafkaConfig;
import com.ministore.order.service.CheckoutSaga;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Payment outcomes — TASK-099.
 *
 * OFF BY DEFAULT, and that is the whole reason this class needs a comment.
 * `payment-events` has no producer until payment-service arrives in Phase 10,
 * and the broker runs with KAFKA_AUTO_CREATE_TOPICS_ENABLE=false — so a running
 * listener would log UNKNOWN_TOPIC_OR_PARTITION on every metadata refresh,
 * indefinitely, for a topic that correctly does not exist yet.
 *
 * The auto-create setting is what makes this merely noisy rather than harmful:
 * with auto-creation on, this consumer would CREATE `payment-events` at the
 * broker default instead of the 6 partitions kafka-events.md specifies, and a
 * partition count can be raised but never lowered — exactly the defect TASK-202
 * records for order-events. Phase 10's payment-service declares the topic,
 * because the producer owns it.
 *
 * So the listener is gated on a property defaulting to false, the same shape as
 * ministore.outbox.relay.enabled. Phase 10 sets it true in application.yml and
 * nothing else changes. The LOGIC is not gated and is fully tested: every
 * consumer test in this project invokes its listener directly, so the switch
 * affects production wiring only.
 *
 * Error policy matches InventoryEventListener, for the same reason: malformed
 * input is skipped because no retry fixes it, a redelivery is skipped because it
 * is success, and anything else rethrows so Kafka retries. A lost
 * PaymentSucceeded would leave a paid order unconfirmed, which is worse than a
 * stalled partition.
 */
@Component
public class PaymentEventListener {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventListener.class);

    private static final String SUCCEEDED = "PaymentSucceeded";
    private static final String FAILED = "PaymentFailed";

    private final CheckoutSaga saga;
    private final ObjectMapper objectMapper;

    public PaymentEventListener(CheckoutSaga saga, ObjectMapper objectMapper) {
        this.saga = saga;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
        topics = KafkaConfig.PAYMENT_EVENTS,
        groupId = "order-service.payment-events",
        autoStartup = "${ministore.payment-events.enabled:false}")
    public void onPaymentEvent(String message) {
        PaymentEventEnvelope envelope;
        try {
            envelope = objectMapper.readValue(message, PaymentEventEnvelope.class);
        } catch (Exception ex) {
            log.error("Skipping unparseable payment event: {}", ex.getMessage());
            return;
        }

        String eventType = envelope.eventType();
        if (eventType == null) {
            log.error("Skipping payment event with no eventType");
            return;
        }

        if (envelope.payload() == null || envelope.payload().orderId() == null) {
            log.error("Skipping {} with no order id", eventType);
            return;
        }

        if (envelope.eventId() == null) {
            // Nothing to deduplicate against. For a payment that matters more
            // than elsewhere: a duplicate PAYMENT_CAPTURE row would make a
            // second genuine payment indistinguishable from a redelivery.
            log.error("Skipping {} for order {} — no eventId to deduplicate on",
                eventType, envelope.payload().orderId());
            return;
        }

        switch (eventType) {
            case SUCCEEDED -> saga.onPaymentSucceeded(envelope);
            case FAILED -> saga.onPaymentFailed(envelope);
            default -> log.debug("Ignoring {} — not part of the checkout saga", eventType);
        }
    }
}
