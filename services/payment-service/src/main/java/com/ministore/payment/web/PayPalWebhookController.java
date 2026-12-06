package com.ministore.payment.web;

import com.ministore.payment.service.PayPalWebhookService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * PayPal's webhook listener — TASK-106.
 *
 * ---------------------------------------------------------------------------
 * THE ONLY UNAUTHENTICATED ENDPOINT IN THIS SERVICE, AND THE SIGNATURE IS THE
 * WHOLE DOOR.
 * ---------------------------------------------------------------------------
 * PayPal cannot hold a customer token, so `SecurityConfig` permits this one
 * path. That makes `PayPalWebhookVerifier` the only thing standing between the
 * internet and a payment status — which is why it fails closed on every path
 * that cannot reach a definite SUCCESS, including the one that matters today:
 * `PAYPAL_WEBHOOK_ID` is unset in development, so **every webhook is currently
 * refused**.
 *
 * ---------------------------------------------------------------------------
 * @RequestBody String, NOT A PARSED OBJECT, AND THAT IS LOAD-BEARING.
 * ---------------------------------------------------------------------------
 * PayPal signs the exact JSON text. Letting Spring parse it to a `Map` and
 * re-serialising for verification yields a document equal in meaning and
 * different in bytes — key order, spacing, number formatting — and then NOTHING
 * verifies, with no clue as to why. The raw string goes to the verifier
 * untouched.
 *
 * ---------------------------------------------------------------------------
 * 200 FOR EVERY OUTCOME EXCEPT A FAILED VERIFICATION.
 * ---------------------------------------------------------------------------
 * PayPal retries anything that is not 2xx. A duplicate and an unhandled event
 * type are both "received, nothing more to do", so answering anything else
 * would ask PayPal to send them again forever. A failed verification is a 400:
 * a genuine PayPal event will verify, so anything that does not is not worth
 * redelivering.
 */
@RestController
@RequestMapping("/api/v1/payments/paypal")
public class PayPalWebhookController {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookController.class);

    private final PayPalWebhookService webhooks;

    public PayPalWebhookController(PayPalWebhookService webhooks) {
        this.webhooks = webhooks;
    }

    /** What happened, for PayPal's dashboard and for anyone reading the logs. */
    public record WebhookResponse(String outcome) {
    }

    @PostMapping("/webhook")
    public ResponseEntity<WebhookResponse> receive(@RequestBody String rawBody,
                                                   HttpServletRequest request) {
        PayPalWebhookService.Outcome outcome = webhooks.handle(headersOf(request), rawBody);

        log.info("PayPal webhook handled: {}", outcome);
        return ResponseEntity.ok(new WebhookResponse(outcome.name()));
    }

    /**
     * Every header, lower-cased.
     *
     * The servlet spec does not promise the case headers arrive in, and PayPal
     * documents them in upper case — so a straight `getHeader("PAYPAL-...")`
     * works on Tomcat and is not guaranteed to elsewhere. Normalising once here
     * means the verifier can look them up without caring.
     */
    private static Map<String, String> headersOf(HttpServletRequest request) {
        Map<String, String> headers = new HashMap<>();
        request.getHeaderNames().asIterator().forEachRemaining(name ->
            headers.put(name.toLowerCase(Locale.ROOT), request.getHeader(name)));
        return headers;
    }
}
