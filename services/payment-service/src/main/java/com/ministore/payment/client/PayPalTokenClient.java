package com.ministore.payment.client;

import com.ministore.common.exception.UpstreamUnavailableException;
import com.ministore.payment.config.PayPalProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * PayPal's OAuth token, fetched and reused — TASK-104.
 *
 * ---------------------------------------------------------------------------
 * WHY A CACHE RATHER THAN A CALL PER REQUEST.
 * ---------------------------------------------------------------------------
 * The sandbox issues tokens with `expires_in` of about **nine hours**, and
 * PayPal's own documentation asks integrators to reuse them rather than
 * requesting one per API call. Fetching per call would add a full round trip to
 * every checkout, and would mean a PayPal outage on the token endpoint breaks
 * payments that an already-held token would have served.
 *
 * ---------------------------------------------------------------------------
 * THE SKEW IS THE PART THAT MATTERS.
 * ---------------------------------------------------------------------------
 * The token is treated as expired **a minute early**. Without that margin a
 * token fetched 32,375 seconds ago passes the check, is attached to a request,
 * and PayPal rejects it as expired somewhere in flight — an intermittent 401
 * on a payment, which is the worst possible place for one. A minute costs
 * nothing against a nine-hour lifetime.
 *
 * ---------------------------------------------------------------------------
 * ONE FETCH AT A TIME, which is a correctness property and not a tuning knob.
 * ---------------------------------------------------------------------------
 * Without the lock, N concurrent checkouts arriving on a cold cache each see no
 * token and each call PayPal. That is not merely wasteful: PayPal rate-limits
 * the token endpoint, so a burst can get itself throttled and fail every one of
 * those checkouts. The lock means the first caller fetches and the rest wait
 * for it. The dashboard's token refresh made the same choice for the same
 * reason (v11.20).
 *
 * ---------------------------------------------------------------------------
 * THE CACHED PAIR IS ONE VOLATILE REFERENCE, AND THE FIRST VERSION WAS RACY.
 * ---------------------------------------------------------------------------
 * It held `token` and `expiresAt` as two separate non-volatile fields, written
 * under the lock and read on the fast path without it. There is no
 * happens-before between those, so a reader could see a TORN pair — and one of
 * the two orderings is the bad one: a **stale token with a fresh expiry** reads
 * as valid, gets attached to a request, and PayPal rejects it. That is exactly
 * the intermittent 401 on a payment that the skew above exists to prevent, so
 * the two halves of this class were working against each other.
 *
 * A single `volatile Token` makes the pair indivisible: a reader sees both
 * fields or neither. It also makes the fast path lock-free, where otherwise
 * every PayPal call in the service would serialise on one lock to read a string.
 *
 * NO TEST CATCHES THIS, and that is recorded rather than papered over. A break
 * probe that deletes the fast path entirely goes UNCAUGHT — correctly, because
 * the re-check inside the lock still returns the cached token, so the request
 * count is unchanged. The fast path is a contention optimisation, not a
 * behaviour; a data race is not reliably observable from a test either. What
 * the probe earned here was the question "why can this be removed with no
 * effect?", which is how the race was found.
 *
 * ---------------------------------------------------------------------------
 * NOT A @Component, AND THE REASON IS A DEPENDENCY THIS SERVICE DOES NOT HAVE.
 * ---------------------------------------------------------------------------
 * It was one, and CI rejected it: "Parameter 0 of constructor in
 * PayPalTokenClient required a bean of type RestClient$Builder that could not
 * be found." **The injectable `RestClient.Builder` BEAN needs
 * spring-boot-starter-restclient**, and payment-service has data-jpa,
 * postgresql, flyway and kafka but no web or restclient starter at all.
 *
 * `ServiceTokenClient` in `common` had already recorded this and taken the same
 * way out: the STATIC `RestClient.builder()` needs no starter, so `PayPalConfig`
 * calls it and passes the result here. order-service is the one place that does
 * inject the bean, and its `RestClientConfig` says why — it wants Boot's shared
 * customizers for an interceptor. There is no interceptor here, so there is
 * nothing to gain from the bean and a dependency to avoid.
 *
 * The constructor still takes a Builder rather than a built RestClient, because
 * the tests supply one carrying a stub request factory to count requests.
 *
 * Basic auth with the client id and secret is what the OAuth2 client-credentials
 * grant specifies, and it is why the secret must never reach a log: this class
 * is the only place it is read.
 */
public class PayPalTokenClient {

    private static final Logger log = LoggerFactory.getLogger(PayPalTokenClient.class);

    /** Treat a token as expired this long before it actually is. See the class comment. */
    private static final Duration SKEW = Duration.ofMinutes(1);

    private final RestClient http;
    private final PayPalProperties paypal;
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * A token and the moment it stops being usable, kept together.
     *
     * One reference rather than two fields so the pair cannot tear — see the
     * class comment for why the torn case is a payment failure and not a
     * cosmetic concern.
     */
    private record Token(String value, Instant expiresAt) {
        boolean isUsable() {
            return Instant.now().isBefore(expiresAt);
        }
    }

    private volatile Token cached;

    public PayPalTokenClient(RestClient.Builder builder, PayPalProperties paypal) {
        this.http = builder.baseUrl(paypal.baseUrl()).build();
        this.paypal = paypal;
    }

    /**
     * A valid access token, fetched only when the cached one is gone or stale.
     *
     * @throws UpstreamUnavailableException when PayPal cannot be reached or
     *         refuses the credentials — the same exception every other upstream
     *         in this project raises, so the caller does not have to know which
     *         service failed to produce a sensible 503.
     */
    public String accessToken() {
        Token held = cached;
        if (held != null && held.isUsable()) {
            return held.value();
        }

        lock.lock();
        try {
            // Re-check inside the lock: whoever held it may have just fetched.
            held = cached;
            if (held != null && held.isUsable()) {
                return held.value();
            }
            return fetch();
        } finally {
            lock.unlock();
        }
    }

    private String fetch() {
        String basic = Base64.getEncoder().encodeToString(
            (paypal.clientId() + ":" + paypal.clientSecret()).getBytes());

        try {
            Map<?, ?> body = http.post()
                .uri("/v1/oauth2/token")
                .header(HttpHeaders.AUTHORIZATION, "Basic " + basic)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body("grant_type=client_credentials")
                .retrieve()
                .body(Map.class);

            if (body == null || body.get("access_token") == null) {
                throw new UpstreamUnavailableException(
                    "PayPal returned no access token.");
            }

            Object expiry = body.get("expires_in");
            long seconds = expiry == null ? 0L : Long.parseLong(String.valueOf(expiry));

            cached = new Token(
                String.valueOf(body.get("access_token")),
                Instant.now().plusSeconds(seconds).minus(SKEW));

            /*
             * The token itself is NEVER logged, not even truncated. A prefix is
             * enough to narrow a brute force and buys nothing a lifetime does
             * not already give.
             */
            log.info("Obtained a PayPal access token, valid for {} seconds", seconds);
            return cached.value();

        } catch (UpstreamUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            /*
             * The message deliberately does NOT include the response body.
             * PayPal echoes the client id in some error payloads, and an
             * exception message ends up in logs that are less protected than
             * `infra/.env`.
             */
            log.error("Could not obtain a PayPal access token from {}", paypal.baseUrl(), e);
            throw new UpstreamUnavailableException(
                "PayPal could not be reached to authorise this payment.");
        }
    }
}
