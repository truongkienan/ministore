package com.ministore.payment.client;

import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.UpstreamUnavailableException;
import com.ministore.payment.config.PayPalProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * PayPal's Orders v2 API — create and capture, for TASK-105.
 *
 * ---------------------------------------------------------------------------
 * EVERY SHAPE HERE WAS MEASURED AGAINST THE SANDBOX, NOT READ OFF A TUTORIAL.
 * ---------------------------------------------------------------------------
 * **THE TWO WAYS TO CREATE AN ORDER DISAGREE ABOUT BOTH THE STATUS AND THE NAME
 * OF THE LINK YOU NEED**, which is the trap this class exists to absorb:
 *
 * | request | `status` | approval link `rel` |
 * |---|---|---|
 * | with `payment_source.paypal.experience_context` | `PAYER_ACTION_REQUIRED` | `payer-action` |
 * | without `payment_source` | `CREATED` | `approve` |
 *
 * Nearly every example of this API shows `rel: "approve"`, and that is the form
 * WITHOUT `payment_source` — but `experience_context` is what carries
 * `return_url` and `cancel_url`, so a real checkout has to send it or the payer
 * never comes back. Sending it renames the link. A client looking for
 * `"approve"` therefore finds nothing, and the natural symptom is a checkout
 * that redirects nowhere with no error raised.
 *
 * `approvalLink` accepts either, so neither form breaks it.
 *
 * ---------------------------------------------------------------------------
 * AN UNAPPROVED CAPTURE IS A BUSINESS FAILURE, NOT AN OUTAGE.
 * ---------------------------------------------------------------------------
 * Capturing before the payer approves gives **HTTP 422 with
 * `ORDER_NOT_APPROVED`** — measured. That must not become an
 * `UpstreamUnavailableException`: PayPal is up and answering correctly, and a
 * 503 would tell the shopper to try again later when the actual fix is to go
 * and approve the payment. So 4xx from PayPal is classified and 5xx or a
 * transport failure is the upstream case.
 *
 * ---------------------------------------------------------------------------
 * THE RAW RESPONSE IS KEPT, because `payment_transactions.provider_response` is
 * a jsonb column and TASK-105 requires "recording every provider call".
 * ---------------------------------------------------------------------------
 * It is the evidence for a dispute, and a decoded subset would be the wrong
 * thing to keep: whatever field turns out to matter is the one nobody thought
 * to map. **It is not logged**, only stored — PayPal echoes payer details in a
 * capture response, and a log is less protected than the database.
 */
public class PayPalOrdersClient {

    private static final Logger log = LoggerFactory.getLogger(PayPalOrdersClient.class);

    /** Shared, thread-safe, and used only to READ - the raw text is what we store. */
    private static final ObjectMapper JSON = new ObjectMapper();

    private final RestClient http;
    private final PayPalTokenClient tokens;
    private final PayPalProperties paypal;

    public PayPalOrdersClient(RestClient.Builder builder, PayPalTokenClient tokens,
                              PayPalProperties paypal) {
        this.http = builder.baseUrl(paypal.baseUrl()).build();
        this.tokens = tokens;
        this.paypal = paypal;
    }

    /**
     * What PayPal said, kept whole.
     *
     * @param orderId       PayPal's own order id — this is the
     *                      `provider_reference` stored against the transaction.
     * @param status        PayPal's status verbatim, NOT mapped to
     *                      `PaymentStatus`. The mapping belongs to the service
     *                      that owns the state machine; a client that decides it
     *                      hides what PayPal actually said.
     * @param approvalLink  where to send the payer, absent on a capture.
     * @param rawResponse   the whole JSON body, for `provider_response`.
     */
    public record PayPalOrder(
        String orderId,
        String status,
        Optional<String> approvalLink,
        Optional<Capture> capture,
        String rawResponse
    ) {
    }

    /**
     * The capture inside a capture response, which is NOT the order around it.
     *
     * ---------------------------------------------------------------------
     * THE ORDER AND THE CAPTURE HAVE DIFFERENT IDS AND DIFFERENT STATUSES,
     * AND CONFUSING THEM IS A PAID-BUT-NOT-PAID BUG.
     * ---------------------------------------------------------------------
     * Measured on 2026-11-30: order `2M128002RX1225353` produced capture
     * `8KV69491X0711710X`. Two different values, and only the second one can
     * be refunded — a refund is issued against a capture, so storing the order
     * id as `provider_reference` leaves the refund path with nothing to call.
     *
     * **The statuses diverge too, and that is the dangerous half.** On capture
     * the ORDER becomes `COMPLETED` whether or not the money settled; it is the
     * CAPTURE that carries `PENDING` when the payer funded from a bank account.
     * So a `settled` check reading the order status would mark an eCheck as
     * paid — precisely the failure this client's caller is written to avoid,
     * reintroduced one level up.
     *
     * @param statusDetails PayPal's reason when the capture has not settled,
     *                      `ECHECK` being the one that occurs in practice.
     *                      Absent when it settled immediately.
     */
    public record Capture(String captureId, String status, Optional<String> statusDetails) {

        /** True only when the money has actually arrived. */
        public boolean isSettled() {
            return "COMPLETED".equalsIgnoreCase(status);
        }
    }

    /**
     * Create an order the payer can approve.
     *
     * @param reference our own order id, sent as `reference_id` so a PayPal
     *                  order can be traced back without consulting our database.
     */
    public PayPalOrder createOrder(String reference, BigDecimal amount, String currency,
                                   String returnUrl, String cancelUrl) {
        if (!paypal.isSettleable(currency)) {
            /*
             * Refused HERE rather than by PayPal, because PayPal's own refusal
             * names the wrong problem first: a VND amount with decimals reports
             * DECIMALS_NOT_SUPPORTED, and rounding it then reveals
             * CURRENCY_NOT_SUPPORTED underneath. See PayPalProperties.
             */
            throw new BadRequestException("CURRENCY_NOT_SETTLEABLE",
                "PayPal cannot settle " + currency + " for this account.");
        }

        Map<String, Object> request = Map.of(
            "intent", "CAPTURE",
            "purchase_units", List.of(Map.of(
                "reference_id", reference,
                "amount", Map.of("currency_code", currency,
                    "value", payPalAmount(amount, currency)))),
            "payment_source", Map.of("paypal", Map.of(
                "experience_context", Map.of(
                    "return_url", returnUrl,
                    "cancel_url", cancelUrl))));

        String raw = call("/v2/checkout/orders", request, reference);
        PayPalOrder order = read(parse(raw), raw);

        log.info("Created PayPal order {} for reference {}, status {}",
            order.orderId(), reference, order.status());
        return order;
    }

    /**
     * Capture an approved order, which is the point money moves.
     *
     * @throws ConflictException when the payer has not approved it yet — a 422
     *         `ORDER_NOT_APPROVED`, which is the caller's problem to resolve and
     *         not a sign PayPal is unwell.
     */
    public PayPalOrder captureOrder(String payPalOrderId) {
        String raw = call("/v2/checkout/orders/" + payPalOrderId + "/capture",
            Map.of(), payPalOrderId);
        PayPalOrder captured = read(parse(raw), raw);

        log.info("Captured PayPal order {}, status {}", payPalOrderId, captured.status());
        return captured;
    }

    /**
     * Returns the RAW response text, not a parsed Map - TASK-184.
     *
     * `provider_response` is a JSONB column whose migration says it holds "the
     * RAW provider payload", and it used to be handed `String.valueOf(map)`:
     * Java's `{id=5O1..., status=CREATED}` rendering, which is not JSON. Every
     * PayPal order creation therefore died at the INSERT with
     * `invalid input syntax for type json` (SQLState 22P02), surfacing as a
     * 409 CONSTRAINT_VIOLATION that names nothing useful.
     *
     * Re-serialising the Map would produce valid JSON and still be the wrong
     * answer: it would be OUR rendering of PayPal's data, silently dropping
     * whatever the Map lost. The webhook learned this already (v11.80) - "PayPal
     * signs the exact JSON text... re-serialising gives a document equal in
     * meaning and different in bytes" - so the body is kept as it arrived and
     * parsed separately.
     */
    private String call(String uri, Object request, String reference) {
        try {
            return http.post()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.accessToken())
                /*
                 * PayPal's own idempotency header. Without it a retried capture
                 * after a timeout can charge twice, which is TASK-108's subject
                 * but costs nothing to get right here.
                 */
                .header("PayPal-Request-Id", reference)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(String.class);

        } catch (RestClientResponseException e) {
            throw classify(e);
        } catch (RuntimeException e) {
            log.error("PayPal call to {} failed before a response arrived", uri, e);
            throw new UpstreamUnavailableException(
                "PayPal could not be reached to process this payment.");
        }
    }

    /**
     * A 4xx is something about this request; a 5xx is something about PayPal.
     *
     * The distinction matters because the two need opposite handling from the
     * shopper's point of view — go and approve the payment, against try again
     * later — and because only one of them should page anybody.
     */
    private RuntimeException classify(RestClientResponseException e) {
        String issue = issueOf(e.getResponseBodyAsString());

        if (e.getStatusCode().is4xxClientError()) {
            log.warn("PayPal refused the call: {} {}", e.getStatusCode(), issue);

            if ("ORDER_NOT_APPROVED".equals(issue)) {
                return new ConflictException("PAYMENT_NOT_APPROVED",
                    "This payment has not been approved by the payer yet.");
            }
            if ("ORDER_ALREADY_CAPTURED".equals(issue)) {
                return new ConflictException("PAYMENT_ALREADY_CAPTURED",
                    "This payment has already been captured.");
            }
            /*
             * PayPal's own issue code is carried through rather than flattened
             * into one code: the storefront can only act on what it is told, and
             * the eight checkout rejections (v11.37) already work that way.
             */
            return new ConflictException("PAYPAL_REFUSED",
                "PayPal refused this payment: " + issue);
        }

        log.error("PayPal returned {} for a payment call: {}", e.getStatusCode(), issue);
        return new UpstreamUnavailableException(
            "PayPal could not process this payment. Please try again shortly.");
    }

    /**
     * PayPal's error code, dug out of `details[0].issue`.
     *
     * Deliberately NOT the whole body: a capture failure can echo payer detail,
     * and this value reaches a log. `UNKNOWN` where the shape is unfamiliar,
     * rather than a substring of a body nobody has looked at.
     */
    private static String issueOf(String body) {
        if (body == null || body.isBlank()) {
            return "UNKNOWN";
        }
        int at = body.indexOf("\"issue\":\"");
        if (at < 0) {
            int name = body.indexOf("\"name\":\"");
            if (name < 0) {
                return "UNKNOWN";
            }
            return body.substring(name + 8, body.indexOf('"', name + 8));
        }
        return body.substring(at + 9, body.indexOf('"', at + 9));
    }

    private static PayPalOrder read(Map<?, ?> body, String raw) {
        if (body == null || body.get("id") == null) {
            throw new UpstreamUnavailableException("PayPal returned no order.");
        }
        return new PayPalOrder(
            String.valueOf(body.get("id")),
            String.valueOf(body.get("status")),
            approvalLink(body),
            capture(body),
            // The bytes PayPal sent, NOT String.valueOf(body) - see call().
            raw);
    }

    /** PayPal's response text as a Map, for reading fields out of. */
    private static Map<?, ?> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new UpstreamUnavailableException("PayPal returned an empty body.");
        }
        try {
            return JSON.readValue(raw, Map.class);
        } catch (RuntimeException e) {
            // A 2xx whose body is not JSON is PayPal being broken, not the
            // caller being wrong - so UPSTREAM, never a 4xx.
            throw new UpstreamUnavailableException("PayPal returned an unreadable body.");
        }
    }

    /**
     * The first capture, dug out of `purchase_units[].payments.captures[]`.
     *
     * Absent on a create response, which has no payments at all. The FIRST
     * capture rather than all of them because this project does not model
     * partial capture — `Payment.completeCapture` sets the full amount, and
     * `ck_payments_captured_within_amount` would reject anything else.
     */
    @SuppressWarnings("unchecked")
    private static Optional<Capture> capture(Map<?, ?> body) {
        if (!(body.get("purchase_units") instanceof List<?> units)) {
            return Optional.empty();
        }

        for (Object unit : units) {
            if (!(unit instanceof Map<?, ?> u)
                || !(u.get("payments") instanceof Map<?, ?> payments)
                || !(payments.get("captures") instanceof List<?> captures)) {
                continue;
            }

            for (Object entry : captures) {
                if (!(entry instanceof Map<?, ?> c) || c.get("id") == null) {
                    continue;
                }
                Optional<String> reason = c.get("status_details") instanceof Map<?, ?> details
                    ? Optional.ofNullable(details.get("reason")).map(String::valueOf)
                    : Optional.empty();

                return Optional.of(new Capture(
                    String.valueOf(c.get("id")),
                    String.valueOf(c.get("status")),
                    reason));
            }
        }
        return Optional.empty();
    }

    /**
     * The link to send the payer to, under EITHER name PayPal uses for it.
     *
     * See the class comment: `payer-action` when `experience_context` is sent,
     * `approve` when it is not. Checking both means neither request form
     * silently yields a checkout that redirects nowhere.
     */
    private static Optional<String> approvalLink(Map<?, ?> body) {
        if (!(body.get("links") instanceof List<?> links)) {
            return Optional.empty();
        }
        return links.stream()
            .filter(Map.class::isInstance)
            .map(Map.class::cast)
            .filter(link -> "payer-action".equals(link.get("rel"))
                || "approve".equals(link.get("rel")))
            .map(link -> String.valueOf(link.get("href")))
            .findFirst();
    }

    /**
     * Render an amount the way PayPal requires: EXACTLY the currency's own
     * number of decimal places.
     *
     * THIS IS NOT COSMETIC - WITHOUT IT NO PAYPAL PAYMENT CAN BE CREATED AT
     * ALL. Found by TASK-184, running E2E-02 end to end for the first time:
     * a USD 25 order was refused with 422 `DECIMAL_PRECISION`, because this
     * project stores money at scale 4 and `toPlainString()` therefore sent
     * `"25.0000"` where USD settles at two.
     *
     * It hid behind the measurement that was supposed to cover it. v11.74
     * probed PayPal with `125.50` typed by hand - already two decimals - so it
     * proved USD settles and said nothing about what this client SENDS. Every
     * test here either mocks the HTTP call or uses a two-decimal literal, so
     * the scale never reached PayPal in anger.
     *
     * ROUNDING MODE IS `UNNECESSARY` ON PURPOSE, AND THAT IS THE WHOLE POINT.
     * Scaling money toward the provider is the one place where "just round it"
     * is the dangerous answer: HALF_UP would let a 25.0050 order be charged as
     * 25.01 silently, so the shopper is billed something the order does not
     * say and the two records disagree for ever. `UNNECESSARY` throws instead,
     * and this turns that into a typed refusal naming both figures. Every
     * amount this system can produce today scales losslessly - prices are
     * entered at two decimals and stored at four - so the refusal is a guard
     * against a future that changes that, not a path taken now.
     *
     * The currency's precision comes from `java.util.Currency`, not a table of
     * our own: USD and EUR are 2, VND is 0, and JPY is 0 - which is exactly
     * the knowledge a hand-written constant gets wrong first.
     */
    private static String payPalAmount(BigDecimal amount, String currency) {
        int digits;
        try {
            digits = Currency.getInstance(currency).getDefaultFractionDigits();
        } catch (IllegalArgumentException e) {
            // Unreachable from createOrder, which checks isSettleable first, but
            // a helper that silently guessed a scale would be worse than loud.
            throw new BadRequestException("CURRENCY_UNKNOWN",
                "Not an ISO 4217 currency: " + currency);
        }

        try {
            return amount.setScale(digits, RoundingMode.UNNECESSARY).toPlainString();
        } catch (ArithmeticException e) {
            throw new BadRequestException("AMOUNT_PRECISION",
                "This amount cannot be charged in " + currency + " without changing it: "
                    + amount.toPlainString() + " needs " + digits + " decimal places.");
        }
    }
}
