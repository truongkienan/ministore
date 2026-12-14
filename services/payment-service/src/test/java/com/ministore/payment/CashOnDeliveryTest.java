package com.ministore.payment;

import com.ministore.payment.domain.PaymentStatus;
import com.ministore.payment.domain.TransactionType;
import com.ministore.payment.event.OrderEventListener;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Cash on Delivery end to end — TASK-103.
 *
 * The listener is invoked DIRECTLY with a crafted envelope rather than through a
 * broker, which is how cart-service tests its equivalent. The envelope is the
 * contract; an embedded broker would add thirty seconds to prove the same thing
 * about the same method.
 *
 * Every test asserts the DATABASE and the OUTBOX, not just a return value. The
 * whole point of TASK-103's design is that the capture, the ledger row and the
 * event commit together, and only the rows show that.
 */
class CashOnDeliveryTest extends AbstractIntegrationTest {

    @Autowired
    private OrderEventListener listener;

    @Test
    void aCodOrderGetsAPendingPaymentAtOrderTime() {
        UUID orderId = UUID.randomUUID();
        listener.onOrderEvent(orderCreated(orderId, "COD", "155000.0000", "VND"));

        Map<String, Object> payment = onlyPayment();
        assertThat(payment).containsEntry("status", PaymentStatus.PENDING.name())
            .containsEntry("method_code", "COD")
            .containsEntry("currency", "VND");
        assertThat(payment.get("amount")).hasToString("155000.0000");

        assertThat(payment.get("captured_amount"))
            .as("nothing is collected at order time")
            .hasToString("0.0000");

        assertThat(outboxCount())
            .as("ordering a COD item is not a payment event")
            .isZero();
    }

    /**
     * A PayPal order gets a PENDING row too, and this test asserted the opposite
     * until TASK-184 ran E2E-02 end to end for the first time.
     *
     * The old version was called aPaypalOrderRecordsNothingYet and its javadoc
     * said "TASK-105 creates its payment when the provider order is created, and
     * a PENDING row written now would leave uq_payments_order already taken when
     * that task arrives". TASK-105 shipped and does no such thing:
     * {@code createApproval} READS an existing payment for its order number,
     * amount and currency, {@code capture} reads one, and
     * {@code PayPalController.requireOwnership} answers 404 when there is none.
     *
     * So the skip made the PayPal path a circle with nothing in it - the endpoint
     * meant to create the row refused to run without it - and a real PayPal order
     * answered 404 and could never be paid.
     *
     * THE "YET" IN THE OLD NAME IS WHY THIS MATTERS. The test was written to
     * describe a temporary state and then outlived it, passing happily while the
     * feature it was deferring to had already arrived. It is the same shape as
     * the OrderShipped comment in v14.21 - true when written, false once the
     * other half landed, and nothing compares the two.
     */
    @Test
    void aPaypalOrderAlsoRecordsAPendingPayment() {
        UUID orderId = UUID.randomUUID();
        listener.onOrderEvent(orderCreated(orderId, "PAYPAL", "99.0000", "USD"));

        Map<String, Object> payment = onlyPayment();
        assertThat(payment.get("method_code"))
            .as("the row carries the order's own method, not a hard-coded COD")
            .isEqualTo("PAYPAL");
        assertThat(payment.get("status"))
            .as("PENDING: nothing is collected until the payer approves at PayPal")
            .isEqualTo("PENDING");

        assertThat(outboxCount())
            .as("ordering is not a payment event; only a capture is")
            .isZero();
    }

    /** An unknown method is not payment-service's business and writes nothing. */
    @Test
    void anUnknownPaymentMethodRecordsNothing() {
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), "BANK_TRANSFER", "99.0000", "USD"));

        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class))
            .as("the branch accepts COD and PAYPAL by name, not anything that arrives")
            .isZero();
    }

    /** The whole flow: ordered, delivered, captured, published. */
    @Test
    void deliveryCapturesTheCashAndQueuesPaymentSucceeded() {
        UUID orderId = UUID.randomUUID();
        listener.onOrderEvent(orderCreated(orderId, "COD", "155000.0000", "VND"));
        listener.onOrderEvent(orderDelivered(orderId));

        Map<String, Object> payment = onlyPayment();
        assertThat(payment).containsEntry("status", PaymentStatus.CAPTURED.name());
        assertThat(payment.get("captured_amount"))
            .as("COD is collected once, in full")
            .hasToString("155000.0000");

        List<Map<String, Object>> ledger = jdbc.queryForList(
            "select type, status, provider_reference from payment_transactions");
        assertThat(ledger).hasSize(1);
        assertThat(ledger.get(0)).containsEntry("type", TransactionType.CAPTURE.name())
            .containsEntry("status", "SUCCESS")
            .containsEntry("provider_reference", null);

        Map<String, Object> event = onlyOutboxRow();
        assertThat(event).containsEntry("event_type", "PaymentSucceeded")
            .containsEntry("aggregate_type", "PAYMENT")
            .containsEntry("aggregate_id", orderId);
    }

    /**
     * The published payload must satisfy order-service's parser, which TASK-099
     * already built and which already consumes this topic.
     *
     * `method` not `paymentMethod` — the name differs from order-events, and
     * getting it wrong leaves order-service with a null field and an order that
     * never reaches PAID. `amount` as a STRING because JSON numbers are
     * IEEE-754 doubles and cannot represent decimal money exactly.
     */
    @Test
    void theEventCarriesTheShapeOrderServiceExpects() {
        UUID orderId = UUID.randomUUID();
        listener.onOrderEvent(orderCreated(orderId, "COD", "155000.0000", "VND"));
        listener.onOrderEvent(orderDelivered(orderId));

        // payload::text because the column is JSONB and the driver hands back a
        // PGobject, which cannot be cast to String.
        //
        // PARSED, not substring-matched, and the first version of this test got
        // that wrong. PostgreSQL normalises JSONB on write — it reorders keys and
        // puts a space after every colon — so `"method":"COD"` never appears in
        // the stored text even though the field is exactly right. Parsing also
        // expresses the real assertion better: that `amount` is a JSON STRING
        // rather than a number, which a substring check can only approximate.
        String payload = jdbc.queryForObject(
            "select payload::text from outbox_events", String.class);
        Map<String, Object> parsed = new ObjectMapper().readValue(payload, Map.class);

        assertThat(parsed)
            .containsEntry("method", "COD")
            .containsEntry("currency", "VND")
            .containsEntry("orderId", orderId.toString());

        assertThat(parsed.get("amount"))
            .as("a JSON number here would be an IEEE-754 double at the far end and "
                + "could not represent decimal money exactly — kafka-events.md "
                + "requires a string")
            .isInstanceOf(String.class)
            .isEqualTo("155000.0000");
    }

    // --- idempotency, which is the design rather than a precaution ---

    /** Kafka is at-least-once. A redelivered OrderCreated must not add a payment. */
    @Test
    void aRedeliveredOrderCreatedDoesNotCreateASecondPayment() {
        UUID orderId = UUID.randomUUID();
        String event = orderCreated(orderId, "COD", "155000.0000", "VND");

        listener.onOrderEvent(event);
        listener.onOrderEvent(event);

        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class))
            .isEqualTo(1);
    }

    /**
     * And the same order arriving under a DIFFERENT eventId — the case TASK-097
     * found the hard way, where keying on the event would let a second one
     * through.
     *
     * WHAT THIS ACTUALLY PROVES is the existsByOrderId guard, not the
     * idempotency key, and the distinction was established by breaking both.
     * Re-deriving the key from the eventId leaves this test GREEN, because the
     * order guard catches the redelivery first; disabling that guard makes both
     * redelivery tests fail on uq_payments_order instead. So the order is what
     * idempotency keys on here, at two levels — and the unique index is the one
     * that survives two consumers racing.
     */
    @Test
    void theSameOrderUnderADifferentEventIdStillCreatesOnlyOnePayment() {
        UUID orderId = UUID.randomUUID();

        listener.onOrderEvent(orderCreated(orderId, "COD", "155000.0000", "VND"));
        listener.onOrderEvent(orderCreated(orderId, "COD", "155000.0000", "VND"));

        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class))
            .as("idempotency keys on the ORDER, not the event — verified by "
                + "breaking the guard and watching uq_payments_order catch it")
            .isEqualTo(1);
    }

    /** A redelivered OrderDelivered must not capture twice or publish twice. */
    @Test
    void aRedeliveredOrderDeliveredCapturesOnce() {
        UUID orderId = UUID.randomUUID();
        listener.onOrderEvent(orderCreated(orderId, "COD", "155000.0000", "VND"));

        listener.onOrderEvent(orderDelivered(orderId));
        listener.onOrderEvent(orderDelivered(orderId));

        assertThat(jdbc.queryForObject(
            "select count(*) from payment_transactions", Integer.class))
            .as("one capture, one ledger row")
            .isEqualTo(1);

        assertThat(outboxCount())
            .as("a second PaymentSucceeded would move the order twice")
            .isEqualTo(1);

        assertThat(onlyPayment().get("captured_amount")).hasToString("155000.0000");
    }

    /** Delivering an order this service has no payment for is not an error. */
    @Test
    void deliveringAnUnknownOrderIsIgnored() {
        listener.onOrderEvent(orderDelivered(UUID.randomUUID()));

        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class))
            .isZero();
        assertThat(outboxCount()).isZero();
    }

    /** An event type this service does not act on changes nothing. */
    @Test
    void anUnrelatedOrderEventIsIgnored() {
        UUID orderId = UUID.randomUUID();
        listener.onOrderEvent("""
            {"eventId":"%s","eventType":"OrderConfirmed","schemaVersion":1,
             "occurredAt":"2026-11-09T10:00:00Z","aggregateType":"ORDER",
             "aggregateId":"%s","correlationId":null,
             "payload":{"orderId":"%s","orderNumber":"MS-2026-0001"}}
            """.formatted(UUID.randomUUID(), orderId, orderId));

        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class))
            .isZero();
    }

    // ------------------------------------------------------------- the fixtures

    private String orderCreated(UUID orderId, String method, String total, String currency) {
        return """
            {"eventId":"%s","eventType":"OrderCreated","schemaVersion":1,
             "occurredAt":"2026-11-09T10:00:00Z","aggregateType":"ORDER",
             "aggregateId":"%s","correlationId":null,
             "payload":{"orderId":"%s","orderNumber":"MS-2026-0001",
                        "customerId":"%s","paymentMethod":"%s",
                        "currency":"%s","totalAmount":"%s"}}
            """.formatted(UUID.randomUUID(), orderId, orderId,
            UUID.randomUUID(), method, currency, total);
    }

    private String orderDelivered(UUID orderId) {
        return """
            {"eventId":"%s","eventType":"OrderDelivered","schemaVersion":1,
             "occurredAt":"2026-11-09T14:00:00Z","aggregateType":"ORDER",
             "aggregateId":"%s","correlationId":null,
             "payload":{"orderId":"%s","orderNumber":"MS-2026-0001",
                        "customerId":"%s","customerEmail":"a@b.test",
                        "deliveredAt":"2026-11-09T14:00:00Z"}}
            """.formatted(UUID.randomUUID(), orderId, orderId, UUID.randomUUID());
    }

    private Map<String, Object> onlyPayment() {
        List<Map<String, Object>> rows = jdbc.queryForList("select * from payments");
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private Map<String, Object> onlyOutboxRow() {
        List<Map<String, Object>> rows = jdbc.queryForList("select * from outbox_events");
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private Integer outboxCount() {
        return jdbc.queryForObject("select count(*) from outbox_events", Integer.class);
    }
}
