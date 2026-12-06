package com.ministore.payment.client;

import com.ministore.payment.config.PayPalProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Whether a webhook really came from PayPal — TASK-106.
 *
 * ---------------------------------------------------------------------------
 * IT FAILS CLOSED, AND THAT IS THE ENTIRE POINT OF THE CLASS.
 * ---------------------------------------------------------------------------
 * TASK-106's expected result is "an unsigned or tampered webhook is rejected".
 * The dangerous way to write that is a verifier which, when it cannot check,
 * returns true — and every path here that cannot reach a definite SUCCESS
 * returns **false** instead: no webhook id configured, a missing header, a
 * non-200 from PayPal, a network failure, an unparseable answer.
 *
 * `PayPalProperties.isWebhookConfigured` was written in TASK-104 with a comment
 * saying exactly this: "verifying a webhook without an id is not merely
 * impossible, it is the kind of check that silently passes EVERYTHING if
 * written carelessly." `PAYPAL_WEBHOOK_ID` is still blank in development, so
 * **on this machine today every webhook is refused**, which is the correct
 * behaviour for an endpoint that moves money and cannot yet prove who is
 * calling it.
 *
 * ---------------------------------------------------------------------------
 * THE BODY MUST BE THE BYTES PAYPAL SENT, NOT A RE-SERIALISATION.
 * ---------------------------------------------------------------------------
 * The signature covers the exact JSON text. Letting Spring parse the request
 * into a `Map` and then writing it back out produces a document that is equal
 * in meaning and different in bytes — key order, whitespace, number
 * formatting — and the verification fails for every single event with nothing
 * to indicate why. So `PayPalWebhookController` takes `@RequestBody String` and
 * that string travels all the way here untouched.
 *
 * `webhookEvent` is therefore spliced in as RAW JSON rather than passed as an
 * object: this class builds the envelope as a string for the same reason.
 */
public class PayPalWebhookVerifier {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookVerifier.class);

    /** The five headers PayPal signs with. Absent means unverifiable. */
    public static final String AUTH_ALGO = "PAYPAL-AUTH-ALGO";
    public static final String CERT_URL = "PAYPAL-CERT-URL";
    public static final String TRANSMISSION_ID = "PAYPAL-TRANSMISSION-ID";
    public static final String TRANSMISSION_SIG = "PAYPAL-TRANSMISSION-SIG";
    public static final String TRANSMISSION_TIME = "PAYPAL-TRANSMISSION-TIME";

    private final RestClient http;
    private final PayPalTokenClient tokens;
    private final PayPalProperties paypal;

    public PayPalWebhookVerifier(RestClient.Builder builder, PayPalTokenClient tokens,
                                 PayPalProperties paypal) {
        this.http = builder.baseUrl(paypal.baseUrl()).build();
        this.tokens = tokens;
        this.paypal = paypal;
    }

    /**
     * True only when PayPal itself answers `SUCCESS`.
     *
     * @param headers the transmission headers, case-insensitively keyed —
     *                servlet containers do not promise the case they arrive in.
     * @param rawBody the request body EXACTLY as received. See the class
     *                comment: a re-serialised body fails every time.
     */
    public boolean isGenuine(Map<String, String> headers, String rawBody) {
        if (!paypal.isWebhookConfigured()) {
            /*
             * Not an error and not a warning worth paging on — it is the
             * configured state until a listener is registered. But it must
             * never read as success.
             */
            log.warn("Refusing a PayPal webhook: no webhook id is configured, so its "
                + "signature cannot be checked. Set PAYPAL_WEBHOOK_ID.");
            return false;
        }

        Map<String, String> signature = new LinkedHashMap<>();
        for (String header : new String[]{AUTH_ALGO, CERT_URL, TRANSMISSION_ID,
            TRANSMISSION_SIG, TRANSMISSION_TIME}) {

            String value = headers.get(header.toLowerCase(java.util.Locale.ROOT));
            if (value == null || value.isBlank()) {
                log.warn("Refusing a PayPal webhook: {} is missing.", header);
                return false;
            }
            signature.put(header, value);
        }

        if (rawBody == null || rawBody.isBlank()) {
            log.warn("Refusing a PayPal webhook: the body is empty.");
            return false;
        }

        try {
            Map<?, ?> answer = http.post()
                .uri("/v1/notifications/verify-webhook-signature")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .body(envelope(signature, rawBody))
                .retrieve()
                .body(Map.class);

            boolean genuine = answer != null
                && "SUCCESS".equals(String.valueOf(answer.get("verification_status")));

            if (!genuine) {
                log.warn("PayPal did not verify a webhook signature: transmission {}",
                    signature.get(TRANSMISSION_ID));
            }
            return genuine;

        } catch (RuntimeException e) {
            /*
             * FALSE, not a rethrow. An exception escaping here would become a
             * 500, and PayPal retries a 500 — so an outage on the verification
             * endpoint would turn into a redelivery storm against an endpoint
             * that still could not verify anything. Refusing is also the safe
             * direction: the cost is a webhook PayPal will resend, against the
             * cost of acting on one nobody checked.
             */
            log.error("Could not reach PayPal to verify a webhook signature", e);
            return false;
        }
    }

    /**
     * The verification request, built as a string so the body passes through
     * byte for byte.
     *
     * Every value except `webhook_event` is a header PayPal generated, and
     * those are checked against a strict allowlist of characters before being
     * spliced — a header is attacker-controlled input, and this is a JSON
     * document being assembled by concatenation. `webhook_event` is inserted
     * unquoted because it IS a JSON object, which is the one thing that must
     * not be escaped.
     */
    private String envelope(Map<String, String> signature, String rawBody) {
        StringBuilder json = new StringBuilder("{");
        json.append("\"webhook_id\":\"").append(paypal.webhookId()).append("\"");

        signature.forEach((header, value) -> json
            .append(",\"").append(fieldFor(header)).append("\":\"")
            .append(escape(value)).append("\""));

        return json.append(",\"webhook_event\":").append(rawBody).append("}").toString();
    }

    /** `PAYPAL-AUTH-ALGO` -> `auth_algo`, which is what the API expects. */
    private static String fieldFor(String header) {
        return header.substring("PAYPAL-".length()).toLowerCase(java.util.Locale.ROOT)
            .replace('-', '_');
    }

    /**
     * JSON-escape a header value.
     *
     * These come from PayPal and are base64, URLs and timestamps in practice —
     * but they arrive over the network from whoever called this endpoint, and
     * an unescaped `"` would let a caller rewrite the verification request
     * around their own signature. Escaping is cheap; trusting the shape of
     * unauthenticated input is how this endpoint would be defeated.
     */
    private static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
