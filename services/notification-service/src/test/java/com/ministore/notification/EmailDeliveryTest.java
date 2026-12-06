package com.ministore.notification;

import com.ministore.notification.client.CustomerEmailClient;
import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationChannel;
import com.ministore.notification.domain.NotificationStatus;
import com.ministore.notification.domain.NotificationType;
import com.ministore.notification.event.DomainEventListener;
import com.ministore.notification.repository.NotificationRepository;
import com.ministore.notification.service.EmailDeliveryWorker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.mongodb.MongoDBContainer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The email channel — TASK-114.
 *
 * ---------------------------------------------------------------------------
 * THE MAIL SENDER IS MOCKED; MAILHOG IS THE MANUAL CHECK.
 * ---------------------------------------------------------------------------
 * TASK-114's expected result is "an order confirmation email appears in the
 * local mail catcher", and MailHog is a docker-compose service — so the
 * appearance itself is a manual step, documented in `docs/testing.md` beside
 * TASK-109's sandbox checklist and for the same reason.
 *
 * What is automated is everything that decides WHETHER and WHAT to send: the
 * queueing, the recipient lookup, the retry, the ceiling, and the fact that a
 * mail outage does not touch the consumer. Those are the parts that can be
 * wrong silently. "Did SMTP work" is the part a human can see at a glance.
 *
 * ---------------------------------------------------------------------------
 * THE WORKER IS OFF BY DEFAULT AND TURNED ON HERE.
 * ---------------------------------------------------------------------------
 * It is `@Scheduled`, so leaving it enabled would have every other test in the
 * module run delivery passes on a timer against an unreachable SMTP host. This
 * class enables it and calls it by hand, which is also the only way to assert
 * what one pass did.
 */
@SpringBootTest
@TestPropertySource(properties = {
    "ministore.notification.create-indexes=true",
    "ministore.notification.email.enabled=true",
    // An hour, so the scheduler never races the explicit calls below.
    "ministore.notification.email.interval=3600000",
    "ministore.notification.email.max-attempts=3"
})
@DisplayName("the email channel")
class EmailDeliveryTest {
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

    @Autowired private EmailDeliveryWorker worker;
    @Autowired private DomainEventListener listener;
    @Autowired private NotificationRepository notifications;

    /*
     * JavaMailSender, not the narrower MailSender the worker takes. Boot's
     * `mailHealthContributor` asks for a JavaMailSender, so replacing the bean
     * with a MailSender mock removes the type it needs and every context in
     * this class fails to start — on a health indicator, which names neither
     * mail nor the mock. The worker's own parameter stays narrow.
     */
    @MockitoBean private JavaMailSender mail;
    @MockitoBean private CustomerEmailClient customers;

    @BeforeEach
    void clear() {
        notifications.deleteAll();
        when(customers.lookup(any()))
            .thenReturn(Optional.of(new Notification.Recipient("buyer@example.test", "A Buyer")));
    }

    private static String orderCreated(UUID eventId, UUID customerId) {
        return """
            {"eventId": "%s", "eventType": "OrderCreated", "schemaVersion": 1,
             "occurredAt": "2026-12-06T10:00:00Z", "aggregateType": "ORDER",
             "aggregateId": "%s", "correlationId": "c1",
             "payload": {"orderId": "%s", "orderNumber": "MS-2026-0001",
                         "customerId": "%s", "totalAmount": "125.5000",
                         "currency": "USD"}}
            """.formatted(eventId, UUID.randomUUID(), UUID.randomUUID(), customerId);
    }

    private Notification only(NotificationChannel channel) {
        return notifications.findAll().stream()
            .filter(n -> n.getChannel() == channel)
            .findFirst()
            .orElseThrow(() -> new AssertionError("no " + channel + " notification"));
    }

    // =====================================================================
    //  Queueing — the consumer's half
    // =====================================================================

    /**
     * ONE EVENT NOW PRODUCES TWO DOCUMENTS, which is why TASK-114 had to widen
     * the unique index.
     *
     * It was on `sourceEventId` alone, so the second channel would have been
     * rejected as a duplicate. `(sourceEventId, channel)` keeps the idempotency
     * and allows the pair.
     */
    @Test
    void anOrderCreatedQueuesAnEmailBesideTheInAppMessage() {
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));

        assertThat(notifications.findAll()).hasSize(2);
        assertThat(only(NotificationChannel.IN_APP).getStatus())
            .isEqualTo(NotificationStatus.SENT);
        assertThat(only(NotificationChannel.EMAIL).getStatus())
            .as("queued, not sent — the worker drains it")
            .isEqualTo(NotificationStatus.PENDING);
    }

    /**
     * THE CONSUMER NEVER CALLS customer-service, which is TASK-114's "never
     * blocking the consumer" made checkable.
     *
     * Resolving the address at consume time is the obvious implementation and
     * the one the task rules out: customer-service being slow would stall a
     * Kafka topic that has nothing to do with it.
     */
    @Test
    void consumingDoesNotResolveTheRecipient() {
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));

        verify(customers, never()).lookup(any());
        assertThat(only(NotificationChannel.EMAIL).getRecipient())
            .as("the address is resolved at DELIVERY time")
            .isNull();
    }

    /** Not every type is worth an email; see EMAILED in the listener. */
    @Test
    void anInAppOnlyTypeQueuesNoEmail() {
        String confirmed = orderCreated(UUID.randomUUID(), UUID.randomUUID())
            .replace("OrderConfirmed", "x")
            .replace("\"OrderCreated\"", "\"OrderConfirmed\"");

        listener.onOrderEvent(confirmed);

        assertThat(notifications.findAll())
            .as("ORDER_CONFIRMED follows ORDER_CREATED within seconds; two emails "
                + "for one purchase is what customers mute")
            .singleElement()
            .satisfies(n -> assertThat(n.getChannel()).isEqualTo(NotificationChannel.IN_APP));
    }

    // =====================================================================
    //  Delivery — the worker's half
    // =====================================================================

    @Test
    void thePassSendsTheQueuedEmailAndMarksItSent() {
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));

        worker.deliverPending();

        verify(mail, times(1)).send(any(SimpleMailMessage.class));

        Notification email = only(NotificationChannel.EMAIL);
        assertThat(email.getStatus()).isEqualTo(NotificationStatus.SENT);
        assertThat(email.getSentAt()).isNotNull();
        assertThat(email.getRecipient().email()).isEqualTo("buyer@example.test");
        assertThat(email.getLastError()).isNull();
    }

    /** A second pass must not send the same email again. */
    @Test
    void aSecondPassDoesNotResend() {
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));

        worker.deliverPending();
        worker.deliverPending();

        verify(mail, times(1)).send(any(SimpleMailMessage.class));
    }

    /** The in-app message is never picked up by the mail worker. */
    @Test
    void theInAppNotificationIsNeverEmailed() {
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));
        worker.deliverPending();

        assertThat(only(NotificationChannel.IN_APP).getRecipient())
            .as("an in-app message has nobody to send to")
            .isNull();
    }

    // =====================================================================
    //  Retry and the ceiling
    // =====================================================================

    /**
     * A FAILED SEND IS RETRIED ON THE NEXT PASS, which is the whole retry
     * mechanism — no scheduler, no queue, just the row still being there.
     */
    @Test
    void aFailedSendIsRetriedAndEventuallySucceeds() {
        doThrow(new MailSendException("smtp down")).when(mail).send(any(SimpleMailMessage.class));
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));

        worker.deliverPending();

        Notification afterFailure = only(NotificationChannel.EMAIL);
        assertThat(afterFailure.getStatus()).isEqualTo(NotificationStatus.FAILED);
        assertThat(afterFailure.getAttempts()).isEqualTo(1);
        assertThat(afterFailure.getLastError()).contains("smtp down");

        org.mockito.Mockito.reset(mail);
        worker.deliverPending();

        Notification afterRecovery = only(NotificationChannel.EMAIL);
        assertThat(afterRecovery.getStatus())
            .as("a FAILED row is picked up again; recovery needs no intervention")
            .isEqualTo(NotificationStatus.SENT);
        assertThat(afterRecovery.getLastError())
            .as("markSent clears the error, so a stale one cannot mislead")
            .isNull();
    }

    /**
     * AND IT STOPS AFTER THE CEILING.
     *
     * Without one, a permanently bad address is retried on every pass forever
     * and the log fills with the same failure until it hides the real ones.
     */
    @Test
    void retryingStopsAtTheCeiling() {
        doThrow(new MailSendException("permanent")).when(mail).send(any(SimpleMailMessage.class));
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));

        for (int pass = 0; pass < 6; pass++) {
            worker.deliverPending();
        }

        assertThat(only(NotificationChannel.EMAIL).getAttempts())
            .as("max-attempts is 3 here; passes beyond it must not try again")
            .isEqualTo(3);
        verify(mail, times(3)).send(any(SimpleMailMessage.class));
    }

    /**
     * A CUSTOMER WITH NO ADDRESS FAILS WITHOUT EVER CALLING SMTP.
     *
     * Empty from the lookup means "there is nobody to email", which is
     * different from "the lookup broke" — and only one of those is worth
     * sending a message about.
     */
    @Test
    void aCustomerWithNoAddressIsNeverSentTo() {
        when(customers.lookup(any())).thenReturn(Optional.empty());
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));

        worker.deliverPending();

        verify(mail, never()).send(any(SimpleMailMessage.class));
        Notification email = only(NotificationChannel.EMAIL);
        assertThat(email.getStatus()).isEqualTo(NotificationStatus.FAILED);
        assertThat(email.getLastError()).contains("No email address");
    }

    /** An unreachable customer-service is a retryable failure, not a crash. */
    @Test
    void anUnreachableCustomerServiceIsRetryable() {
        when(customers.lookup(any())).thenThrow(new IllegalStateException("connect refused"));
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));

        worker.deliverPending();

        Notification email = only(NotificationChannel.EMAIL);
        assertThat(email.getStatus()).isEqualTo(NotificationStatus.FAILED);
        assertThat(email.getAttempts()).isEqualTo(1);
        assertThat(email.getLastError()).contains("resolve the recipient");
    }

    /**
     * THE MESSAGE CARRIES THE RENDERED SUBJECT AND BODY, not the raw event.
     *
     * Worth asserting because the payload is stored on the document too, and
     * sending that instead would be a plausible mistake that only a human
     * reading the inbox would notice.
     */
    @Test
    void theMessageUsesTheRenderedText() {
        listener.onOrderEvent(orderCreated(UUID.randomUUID(), UUID.randomUUID()));
        worker.deliverPending();

        org.mockito.ArgumentCaptor<SimpleMailMessage> sent =
            org.mockito.ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(sent.capture());

        Notification email = only(NotificationChannel.EMAIL);
        assertThat(sent.getValue().getSubject()).isEqualTo(email.getRenderedSubject());
        assertThat(sent.getValue().getText()).isEqualTo(email.getRenderedBody());
        assertThat(sent.getValue().getTo()).containsExactly("buyer@example.test");
        assertThat(sent.getValue().getFrom()).isEqualTo("no-reply@ministore.test");
    }

    /** Both channels still deduplicate independently under redelivery. */
    @Test
    void aRedeliveredEventStillProducesOnePairOfNotifications() {
        String message = orderCreated(UUID.randomUUID(), UUID.randomUUID());

        listener.onOrderEvent(message);
        listener.onOrderEvent(message);

        List<Notification> all = notifications.findAll();
        assertThat(all).hasSize(2);
        assertThat(all).extracting(Notification::getChannel)
            .containsExactlyInAnyOrder(NotificationChannel.IN_APP, NotificationChannel.EMAIL);
    }
}
