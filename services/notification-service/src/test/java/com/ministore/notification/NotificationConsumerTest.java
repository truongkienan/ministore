package com.ministore.notification;

import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationChannel;
import com.ministore.notification.domain.NotificationStatus;
import com.ministore.notification.domain.NotificationType;
import com.ministore.notification.event.DomainEventListener;
import com.ministore.notification.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.mongodb.MongoDBContainer;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Events become notifications exactly once — TASK-113's expected result.
 *
 * ---------------------------------------------------------------------------
 * NO KAFKA HERE, AND THAT IS THE RIGHT BOUNDARY.
 * ---------------------------------------------------------------------------
 * `onOrderEvent` and `onPaymentEvent` are called directly with the JSON a
 * broker would have delivered — the real `@KafkaListener` methods, so the
 * topic routing each one represents is exercised rather than bypassed.
 *
 * An embedded broker would test Spring Kafka's deserialisation and this
 * service's offset handling, neither of which TASK-113 is about, and would add
 * tens of seconds per run.
 *
 * **What matters is the idempotency**, and redelivery is exactly "the same
 * bytes arrive twice" — which this reproduces faithfully by calling twice. A
 * broker would make the test slower and no more convincing.
 *
 * ---------------------------------------------------------------------------
 * THE INDEX COMES FROM THE APPLICATION, NOT FROM THIS TEST.
 * ---------------------------------------------------------------------------
 * `create-indexes: true` here turns `MongoIndexConfig` back on — the test yml
 * disables it because the shared Mongo there is deliberately unreachable. So
 * the unique `sourceEventId` index under test is **the one production
 * creates**, not one the test made for itself. `NotificationDocumentTest`
 * builds its own by hand, which asserts the schema is right but says nothing
 * about whether the application ever creates it. That gap is the defect
 * TASK-113 found.
 */
@SpringBootTest
@TestPropertySource(properties = "ministore.notification.create-indexes=true")
@DisplayName("domain events become notifications exactly once")
class NotificationConsumerTest {
    /**
     * TASK-115 wired a resource server, so `customerJwtDecoder` must build
     * before this context starts - even for a class that makes no HTTP
     * request. Without the key every test in the module fails at bean
     * creation, naming neither the yaml nor the property (v11.77).
     */
    @DynamicPropertySource
    static void customerToken(DynamicPropertyRegistry registry) {
        CustomerTokenFixture.register(registry);
    }


    @ServiceConnection
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8");

    static {
        MONGO.start();
    }

    @Autowired private DomainEventListener listener;
    @Autowired private NotificationRepository notifications;

    @BeforeEach
    void clear() {
        notifications.deleteAll();
    }

    /** The envelope shape `EventEnvelope` produces, payload embedded as an object. */
    private static String event(UUID eventId, String eventType, String payload) {
        return """
            {"eventId": "%s",
             "eventType": "%s",
             "schemaVersion": 1,
             "occurredAt": "2026-12-06T10:00:00Z",
             "aggregateType": "ORDER",
             "aggregateId": "%s",
             "correlationId": "corr-1",
             "payload": %s}
            """.formatted(eventId, eventType, UUID.randomUUID(), payload);
    }

    /**
     * Only the in-app notifications.
     *
     * TASK-114 made one event produce TWO documents for most types - an in-app
     * message and an email - so a bare `findAll()` count now conflates the two
     * channels. These tests are about CONSUMPTION, so they count the channel
     * every event produces; `EmailDeliveryTest` owns the email half.
     */
    private List<Notification> inApp() {
        return notifications.findAll().stream()
            .filter(n -> n.getChannel() == NotificationChannel.IN_APP)
            .toList();
    }

    private static String orderPayload(UUID customerId) {
        return """
            {"orderId": "%s", "orderNumber": "MS-2026-0001", "customerId": "%s",
             "totalAmount": "125.5000", "currency": "USD"}
            """.formatted(UUID.randomUUID(), customerId);
    }

    // =====================================================================
    //  The expected result
    // =====================================================================

    /** Placing an order produces a notification the customer can read. */
    @Test
    void anOrderCreatedBecomesANotification() {
        UUID customer = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();

        listener.onOrderEvent(event(eventId, "OrderCreated", orderPayload(customer)));

        List<Notification> all = inApp();
        assertThat(all).hasSize(1);

        assertThat(notifications.findAll())
            .as("TASK-114 queues an email beside it; EmailDeliveryTest owns that half")
            .hasSize(2);

        Notification saved = all.get(0);
        assertThat(saved.getType()).isEqualTo(NotificationType.ORDER_CREATED);
        assertThat(saved.getCustomerId()).isEqualTo(customer);
        assertThat(saved.getSourceEventId()).isEqualTo(eventId);
        assertThat(saved.getRenderedSubject()).contains("MS-2026-0001");
        assertThat(saved.getRenderedBody()).isNotBlank();

        assertThat(saved.getChannel())
            .as("IN_APP, because no event carries an email address — TASK-114's problem")
            .isEqualTo(NotificationChannel.IN_APP);
        assertThat(saved.getStatus())
            .as("an in-app notification is delivered by being recorded")
            .isEqualTo(NotificationStatus.SENT);
    }

    /**
     * **EXACTLY ONE NOTIFICATION, EVEN IF THE EVENT IS REDELIVERED.**
     *
     * This is TASK-113's expected result verbatim. Kafka is at-least-once, so
     * the same bytes arriving twice is routine rather than exceptional — and
     * the second call must be a silent no-op, because throwing would park a
     * perfectly good event on the dead-letter topic.
     */
    @Test
    void aRedeliveredEventProducesNoSecondNotification() {
        UUID customer = UUID.randomUUID();
        String message = event(UUID.randomUUID(), "OrderCreated", orderPayload(customer));

        listener.onOrderEvent(message);
        listener.onOrderEvent(message);

        assertThat(inApp())
            .as("one event, one in-app notification, however many times it arrives")
            .hasSize(1);
        assertThat(notifications.findAll())
            .as("and one email beside it, not two - the unique index is on "
                + "(sourceEventId, channel), so each channel deduplicates separately")
            .hasSize(2);
    }

    /**
     * BUT FOUR DIFFERENT EVENTS ABOUT ONE ORDER PRODUCE FOUR NOTIFICATIONS.
     *
     * The other half of idempotency, and the one a careless key gets wrong.
     * Deduplicating on `orderId` would collapse these into one and the
     * customer would never hear that their order shipped. The key is the
     * EVENT, not the order.
     */
    @Test
    void differentEventsAboutOneOrderEachNotify() {
        UUID customer = UUID.randomUUID();
        String payload = orderPayload(customer);

        for (String type : List.of("OrderCreated", "OrderConfirmed",
            "OrderShipped", "OrderDelivered")) {
            listener.onOrderEvent(event(UUID.randomUUID(), type, payload));
        }

        assertThat(inApp())
            .as("a customer should hear about each step, not just the first")
            .hasSize(4);
    }

    /**
     * EVERY TYPE THIS SERVICE HANDLES IS ACTUALLY CONSUMED — TASK-116.
     *
     * The loop above counts four order events; this asserts that each of the
     * seven named in TASK-113 arrives, is matched, and produces a notification
     * of the right type for the right customer.
     *
     * **`OrderCancelled` had never been consumed by any test before this.**
     * It was in `HANDLED` and in the renderer and nothing exercised either —
     * the same incidental-coverage gap TASK-109 found in payment-service,
     * where a branch runs without anything asserting what it did.
     *
     * Parameterised on the event NAME rather than the enum, because the thing
     * that can break is the string-to-enum mapping in `HANDLED`: a typo there
     * makes the event silently unhandled, which looks exactly like an event
     * that never arrived.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "OrderCreated,ORDER_CREATED,order-events",
        "OrderConfirmed,ORDER_CONFIRMED,order-events",
        "OrderCancelled,ORDER_CANCELLED,order-events",
        "OrderShipped,ORDER_SHIPPED,order-events",
        "OrderDelivered,ORDER_DELIVERED,order-events",
        "PaymentSucceeded,PAYMENT_SUCCEEDED,payment-events",
        "PaymentFailed,PAYMENT_FAILED,payment-events"
    })
    void everyHandledEventTypeProducesANotification(String eventName,
                                                    NotificationType expected,
                                                    String topic) {
        UUID customer = UUID.randomUUID();
        String message = event(UUID.randomUUID(), eventName, orderPayload(customer));

        if ("order-events".equals(topic)) {
            listener.onOrderEvent(message);
        } else {
            listener.onPaymentEvent(message);
        }

        assertThat(inApp())
            .as("%s produced no in-app notification", eventName)
            .singleElement()
            .satisfies(saved -> {
                assertThat(saved.getType()).isEqualTo(expected);
                assertThat(saved.getCustomerId()).isEqualTo(customer);
                assertThat(saved.getRenderedSubject()).isNotBlank();
            });
    }

    // =====================================================================
    //  Payment events
    // =====================================================================

    @Test
    void aPaymentSucceededNotifiesWithTheAmountAsSent() {
        UUID customer = UUID.randomUUID();
        String payload = """
            {"paymentId": "%s", "orderId": "%s", "orderNumber": "MS-2026-0002",
             "customerId": "%s", "method": "PAYPAL", "amount": "125.5000",
             "currency": "USD", "providerReference": "CAP-1"}
            """.formatted(UUID.randomUUID(), UUID.randomUUID(), customer);

        listener.onPaymentEvent(event(UUID.randomUUID(), "PaymentSucceeded", payload));

        Notification saved = notifications.findAll().get(0);
        assertThat(saved.getType()).isEqualTo(NotificationType.PAYMENT_SUCCEEDED);
        assertThat(saved.getRenderedBody())
            .as("the amount is printed as the STRING it arrived as; parsing it to a "
                + "double would undo why kafka-events.md sends it that way")
            .contains("125.5000 USD");
    }

    /**
     * A FAILURE TELLS THE CUSTOMER WHAT TO DO, NOT WHAT PAYPAL SAID.
     *
     * `INSTRUMENT_DECLINED` is for operators. To a customer it explains
     * nothing they can act on and reads like an accusation; the useful content
     * is "try again or use another method".
     */
    @Test
    void aPaymentFailedDoesNotLeakTheProviderErrorCode() {
        String payload = """
            {"paymentId": "%s", "orderId": "%s", "orderNumber": "MS-2026-0003",
             "customerId": "%s", "method": "PAYPAL", "amount": "125.5000",
             "currency": "USD", "errorCode": "INSTRUMENT_DECLINED",
             "errorMessage": "The payment method was declined by the issuer."}
            """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

        listener.onPaymentEvent(event(UUID.randomUUID(), "PaymentFailed", payload));

        Notification saved = notifications.findAll().get(0);
        assertThat(saved.getRenderedBody())
            .doesNotContain("INSTRUMENT_DECLINED")
            .contains("try again");

        assertThat(saved.getPayload())
            .as("but the code IS kept on the payload, where support can find it")
            .containsEntry("errorCode", "INSTRUMENT_DECLINED");
    }

    // =====================================================================
    //  Events this service does not act on
    // =====================================================================

    /**
     * AN UNHANDLED TYPE IS IGNORED SILENTLY, NOT PARKED ON THE DLT.
     *
     * Both topics carry types with no notification — `PaymentRefunded` today,
     * more later. Throwing would page someone about an event working exactly
     * as designed.
     */
    @Test
    void anUnhandledEventTypeIsIgnored() {
        listener.onPaymentEvent(
            event(UUID.randomUUID(), "PaymentRefunded", orderPayload(UUID.randomUUID())));

        assertThat(notifications.findAll())
            .as("neither channel, for a type this service does not handle")
            .isEmpty();
    }

    /** An event naming no customer has nobody to notify, and that is not an error. */
    @Test
    void anEventWithNoCustomerIsIgnored() {
        String payload = """
            {"orderId": "%s", "orderNumber": "MS-2026-0004"}
            """.formatted(UUID.randomUUID());

        listener.onOrderEvent(event(UUID.randomUUID(), "OrderCreated", payload));

        assertThat(notifications.findAll()).isEmpty();
    }

    /**
     * THE PAYLOAD IS READ AS A NESTED OBJECT, NOT AS A STRING.
     *
     * `EventEnvelope` embeds it with `@JsonRawValue`. Reading it as a string
     * would yield a node whose every field lookup returns null — which looks
     * exactly like an event with no customer, so nothing would be notified and
     * nothing would fail. This passing is what shows the distinction is right.
     */
    @Test
    void theNestedPayloadIsActuallyRead() {
        UUID customer = UUID.randomUUID();

        listener.onOrderEvent(event(UUID.randomUUID(), "OrderCreated", orderPayload(customer)));

        assertThat(inApp())
            .singleElement()
            .satisfies(saved -> {
                assertThat(saved.getCustomerId()).isEqualTo(customer);
                assertThat(saved.getPayload()).containsEntry("currency", "USD");
            });
    }
}
