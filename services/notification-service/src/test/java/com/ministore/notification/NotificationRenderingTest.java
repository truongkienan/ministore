package com.ministore.notification;

import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationChannel;
import com.ministore.notification.domain.NotificationType;
import com.ministore.notification.event.NotificationRenderer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What each event type says to a customer — TASK-116.
 *
 * ---------------------------------------------------------------------------
 * AN AUDIT CAME FIRST, AND ONE TYPE HAD NEVER BEEN EXERCISED AT ALL.
 * ---------------------------------------------------------------------------
 * TASK-116 asks for "consumer tests for each event type". Counting what
 * existed first: `OrderCreated`, `PaymentSucceeded` and `PaymentFailed` had
 * real assertions; `OrderConfirmed`, `OrderShipped` and `OrderDelivered`
 * appeared only inside a loop that COUNTED documents without reading a word of
 * them; and **`OrderCancelled` appeared nowhere** — the renderer carried a
 * branch for it that no test had ever run.
 *
 * That is the same shape TASK-109 found in payment-service: incidental
 * coverage executes code without asserting anything about it, so a whole
 * branch can be wrong and every suite stays green.
 *
 * ---------------------------------------------------------------------------
 * NO SPRING, NO MONGO, NO KAFKA.
 * ---------------------------------------------------------------------------
 * Rendering is a pure function of a type and a payload. Driving it through a
 * container would be slower and would conflate "the wording is right" with
 * "the plumbing works", which `NotificationConsumerTest` already owns.
 */
@DisplayName("what each event type says to a customer")
class NotificationRenderingTest {

    private final NotificationRenderer renderer = new NotificationRenderer();
    private final ObjectMapper json = new ObjectMapper();

    private Notification render(NotificationType type, String payload) {
        JsonNode node = json.readTree(payload);
        return renderer.render(type, NotificationChannel.IN_APP,
            UUID.randomUUID(), UUID.randomUUID(), node);
    }

    private Notification renderOrder(NotificationType type) {
        return render(type, """
            {"orderId": "%s", "orderNumber": "MS-2026-0001",
             "customerId": "%s", "totalAmount": "125.5000", "currency": "USD"}
            """.formatted(UUID.randomUUID(), UUID.randomUUID()));
    }

    /**
     * EVERY TYPE PRODUCES SOMETHING A PERSON COULD READ.
     *
     * The parameterised sweep is what makes "for each event type" true by
     * construction: adding an eighth `NotificationType` without a wording for
     * it fails here rather than shipping an empty notification.
     *
     * It asserts shape rather than text — the per-type wording is pinned
     * individually below — but shape is what a missing switch branch breaks.
     */
    @ParameterizedTest
    @EnumSource(NotificationType.class)
    void everyTypeRendersAReadableSubjectAndBody(NotificationType type) {
        Notification rendered = renderOrder(type);

        assertThat(rendered.getRenderedSubject())
            .as("%s has no subject", type)
            .isNotBlank();
        assertThat(rendered.getRenderedBody())
            .as("%s has no body", type)
            .isNotBlank()
            .endsWith(".");
        assertThat(rendered.getType()).isEqualTo(type);
    }

    /** No type leaks a raw enum name or a placeholder into what a customer reads. */
    @ParameterizedTest
    @EnumSource(NotificationType.class)
    void noTypeLeaksItsEnumNameToTheCustomer(NotificationType type) {
        Notification rendered = renderOrder(type);

        assertThat(rendered.getRenderedSubject() + " " + rendered.getRenderedBody())
            .as("%s shows its internal name to a shopper", type)
            .doesNotContain(type.name())
            .doesNotContain("null")
            .doesNotContain("{");
    }

    // =====================================================================
    //  The seven, individually
    // =====================================================================

    @Test
    void orderCreatedConfirmsReceipt() {
        Notification n = renderOrder(NotificationType.ORDER_CREATED);

        assertThat(n.getRenderedSubject()).isEqualTo("We have received order MS-2026-0001");
        assertThat(n.getRenderedBody()).contains("awaiting confirmation");
    }

    @Test
    void orderConfirmedSaysItIsBeingPrepared() {
        Notification n = renderOrder(NotificationType.ORDER_CONFIRMED);

        assertThat(n.getRenderedSubject()).contains("MS-2026-0001");
        assertThat(n.getRenderedBody()).contains("being prepared");
    }

    /**
     * ORDER_CANCELLED, WHICH NOTHING HAD EVER RENDERED BEFORE THIS TEST.
     *
     * It is also the one whose wording carries an obligation: a cancelled
     * order may have been paid for, so the message says the money comes back.
     * Saying nothing about it is the difference between a customer who waits
     * and a customer who contacts support.
     */
    @Test
    void orderCancelledPromisesAnyPaymentBack() {
        Notification n = renderOrder(NotificationType.ORDER_CANCELLED);

        assertThat(n.getRenderedSubject()).isEqualTo("Your order was cancelled");
        assertThat(n.getRenderedBody())
            .as("a cancelled order may already have been paid for")
            .contains("returned");
    }

    @Test
    void orderShippedSaysItIsOnItsWay() {
        Notification n = renderOrder(NotificationType.ORDER_SHIPPED);

        assertThat(n.getRenderedSubject()).isEqualTo("Your order is on its way");
        assertThat(n.getRenderedBody()).contains("despatched");
    }

    @Test
    void orderDeliveredThanksTheCustomer() {
        Notification n = renderOrder(NotificationType.ORDER_DELIVERED);

        assertThat(n.getRenderedSubject()).isEqualTo("Your order has been delivered");
        assertThat(n.getRenderedBody()).contains("Thank you");
    }

    /**
     * THE AMOUNT IS PRINTED AS THE STRING IT ARRIVED AS.
     *
     * `kafka-events.md` sends amounts as decimal strings precisely because
     * JSON numbers cannot represent money exactly. Parsing one to format it
     * would undo that in the one place a customer reads the figure.
     */
    @Test
    void paymentSucceededShowsTheAmountExactlyAsSent() {
        Notification n = render(NotificationType.PAYMENT_SUCCEEDED, """
            {"paymentId": "%s", "orderNumber": "MS-2026-0002", "customerId": "%s",
             "method": "PAYPAL", "amount": "125.5000", "currency": "USD"}
            """.formatted(UUID.randomUUID(), UUID.randomUUID()));

        assertThat(n.getRenderedSubject()).isEqualTo("Payment received");
        assertThat(n.getRenderedBody()).contains("125.5000 USD");
    }

    /**
     * AN AMOUNT WITHOUT A CURRENCY IS NOT PRINTED AT ALL.
     *
     * "We have received your payment of 125.5000" is worse than saying no
     * figure: currency travels with the amount everywhere in this system, and
     * a bare number invites the reader to assume their own.
     */
    @Test
    void anAmountWithNoCurrencyIsOmittedRatherThanGuessed() {
        Notification n = render(NotificationType.PAYMENT_SUCCEEDED, """
            {"orderNumber": "MS-2026-0003", "customerId": "%s", "amount": "125.5000"}
            """.formatted(UUID.randomUUID()));

        assertThat(n.getRenderedBody())
            .doesNotContain("125.5000")
            .contains("We have received your payment");
    }

    /**
     * A FAILURE TELLS THE CUSTOMER WHAT TO DO, NOT WHAT PAYPAL SAID.
     *
     * `INSTRUMENT_DECLINED` is for operators; to a shopper it explains nothing
     * actionable and reads like an accusation. The code stays on the payload
     * where support can find it.
     */
    @Test
    void paymentFailedKeepsTheProviderCodeOffTheMessage() {
        Notification n = render(NotificationType.PAYMENT_FAILED, """
            {"orderNumber": "MS-2026-0004", "customerId": "%s", "amount": "125.5000",
             "currency": "USD", "errorCode": "INSTRUMENT_DECLINED",
             "errorMessage": "The payment method was declined by the issuer."}
            """.formatted(UUID.randomUUID()));

        assertThat(n.getRenderedSubject()).isEqualTo("There was a problem with your payment");
        assertThat(n.getRenderedBody())
            .doesNotContain("INSTRUMENT_DECLINED")
            .doesNotContain("declined by the issuer")
            .contains("try again");

        assertThat(n.getPayload())
            .as("but support can still find it")
            .containsEntry("errorCode", "INSTRUMENT_DECLINED");
    }

    // =====================================================================
    //  Missing fields
    // =====================================================================

    /**
     * AN EVENT WITH NO ORDER NUMBER STILL READS AS ENGLISH.
     *
     * Every order event carries one today, so this is about what happens when
     * one does not rather than about a case that occurs — and the answer must
     * not be "Order null has been despatched."
     */
    @Test
    void aMissingOrderNumberDegradesToPlainWording() {
        Notification n = render(NotificationType.ORDER_SHIPPED, """
            {"customerId": "%s"}
            """.formatted(UUID.randomUUID()));

        assertThat(n.getRenderedSubject()).doesNotContain("null");
        assertThat(n.getRenderedBody())
            .doesNotContain("null")
            .startsWith("Your order");
    }

    /** The payload is kept alongside the text, flattened to top-level scalars. */
    @Test
    void thePayloadIsKeptBesideTheRenderedText() {
        Notification n = renderOrder(NotificationType.ORDER_CREATED);

        assertThat(n.getPayload())
            .containsEntry("orderNumber", "MS-2026-0001")
            .containsEntry("currency", "USD");
    }
}
