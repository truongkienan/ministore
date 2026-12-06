package com.ministore.payment.event;

import com.ministore.common.outbox.OutboxEvent;
import com.ministore.common.outbox.OutboxEventRepository;
import com.ministore.payment.domain.Payment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * The one place payment events are written — TASK-107.
 *
 * ---------------------------------------------------------------------------
 * THROUGH THE OUTBOX, NEVER A DIRECT KafkaTemplate.send.
 * ---------------------------------------------------------------------------
 * The payment row, the ledger row and the event row all commit together. A
 * direct send would leave a window where a crash means money taken and
 * order-service never told — an order stuck at its old status with the
 * customer charged. `OrderEventListener` already said this for Cash on
 * Delivery; TASK-107 makes it true for the three PayPal paths as well.
 *
 * ---------------------------------------------------------------------------
 * THREE CALLERS, ONE SHAPE, WHICH IS WHY THIS IS A CLASS AND NOT A METHOD.
 * ---------------------------------------------------------------------------
 * COD capture on delivery, PayPal capture from the storefront, and PayPal's
 * webhook all publish the same events. Before this, the COD path built its
 * outbox row inline — fine while it was the only one, and a guarantee of drift
 * the moment it was not. `kafka-events.md` specifies these payloads, and one
 * builder means one thing to keep matching it.
 *
 * ---------------------------------------------------------------------------
 * KEYED ON orderId, WHICH kafka-events.md CHOSE AND EXPLAINS.
 * ---------------------------------------------------------------------------
 * `aggregateId` becomes the Kafka key. The topic is keyed by `orderId` rather
 * than `paymentId` so that every attempt against one order lands on the same
 * partition and stays ordered relative to the others — a failed attempt
 * followed by a successful one must not arrive the wrong way round.
 */
@Component
public class PaymentEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventPublisher.class);

    /**
     * What `outbox_events.aggregate_type` holds for every row this service
     * writes.
     *
     * UPPER CASE, matching what `OrderEventListener` has written since
     * TASK-103. Extracting this constant is how the value nearly changed: the
     * new class was written with "Payment" and `CashOnDeliveryTest` caught it
     * — the exact drift this class exists to prevent, introduced while
     * preventing it.
     */
    public static final String AGGREGATE = "PAYMENT";

    public static final String PAYMENT_SUCCEEDED = "PaymentSucceeded";
    public static final String PAYMENT_FAILED = "PaymentFailed";
    public static final String PAYMENT_REFUNDED = "PaymentRefunded";

    private final OutboxEventRepository outbox;
    private final ObjectMapper objectMapper;

    public PaymentEventPublisher(OutboxEventRepository outbox, ObjectMapper objectMapper) {
        this.outbox = outbox;
        this.objectMapper = objectMapper;
    }

    /**
     * The money arrived — order-service advances the order to PAID.
     *
     * Published only when funds have genuinely settled. An eCheck capture that
     * PayPal accepted but has not cleared is NOT a success, and
     * `PayPalPaymentService` deliberately publishes nothing for it: the
     * webhook does, later, if and when it completes.
     */
    public void paymentSucceeded(Payment payment) {
        publish(payment, PAYMENT_SUCCEEDED, PaymentSucceededPayload.of(payment));
    }

    /**
     * The money will not arrive — order-service compensates.
     *
     * `errorCode` is PayPal's own where there is one, because the storefront
     * and the dashboard can only act on what they are told, and a single
     * flattened code would make a declined card indistinguishable from an
     * expired approval.
     */
    public void paymentFailed(Payment payment, String errorCode, String errorMessage) {
        publish(payment, PAYMENT_FAILED,
            PaymentFailedPayload.of(payment, errorCode, errorMessage));
    }

    /**
     * Money that had settled has gone back.
     *
     * NOT the same as a failure, and conflating them would be a real defect:
     * a failed payment never took the money, so order-service may cancel and
     * release stock, whereas a refund means a completed order is being undone
     * and the goods may already have shipped. The two need different handling,
     * so they are different events.
     */
    public void paymentRefunded(Payment payment, String amount, String providerReference) {
        publish(payment, PAYMENT_REFUNDED,
            PaymentRefundedPayload.of(payment, amount, providerReference));
    }

    private void publish(Payment payment, String eventType, Object payload) {
        outbox.save(new OutboxEvent(
            AGGREGATE,
            // The ORDER id, not the payment id — see the class comment.
            payment.getOrderId(),
            eventType,
            objectMapper.writeValueAsString(payload)));

        log.info("Queued {} for payment {} on order {}",
            eventType, payment.getId(), payment.getOrderNumber());
    }
}
