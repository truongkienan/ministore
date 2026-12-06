package com.ministore.payment;

import com.ministore.payment.client.PayPalTokenClient;
import com.ministore.payment.config.PayPalProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A sandbox token call succeeds — the live half of TASK-104's expected result.
 *
 * ---------------------------------------------------------------------------
 * NO SPRING AND NO DATABASE, which is the point of it being a separate class.
 * ---------------------------------------------------------------------------
 * The first version of this lived in `PayPalCredentialsTest` and extended
 * `AbstractIntegrationTest`, so it dragged in a PostgreSQL container — and
 * failed on a machine with Docker stopped, with "Could not find a valid Docker
 * environment". It needs neither: `PayPalTokenClient` takes a
 * `RestClient.Builder` and a properties record, both of which can be
 * constructed by hand.
 *
 * So the two halves of the expected result are split by what they actually
 * need. The binding half is an integration test in `PayPalCredentialsTest`,
 * because only a running context can show that `@ConfigurationPropertiesScan`
 * reaches the record. This half is a plain unit test that talks to PayPal.
 *
 * ---------------------------------------------------------------------------
 * IT SKIPS WHERE THERE ARE NO CREDENTIALS, AND THAT IS NOT A WEAKNESS.
 * ---------------------------------------------------------------------------
 * `infra/.env` is git-ignored, so **CI has no credentials and never will**.
 * Asserting the live call unconditionally would make the build red everywhere
 * except one laptop. A skipped test is honest; one that "passed" by calling
 * PayPal with `test-client-id` would assert nothing while looking green.
 *
 * To run it: `set -a && source infra/.env && set +a` first, the same way
 * `start-all.sh` loads everything else.
 */
@DisplayName("a PayPal sandbox token call succeeds")
class PayPalTokenClientTest {

    private static final String SANDBOX = "https://api-m.sandbox.paypal.com";

    /** The real credentials, or null when they are not in the environment. */
    private static PayPalProperties fromEnvironment() {
        String clientId = System.getenv("PAYPAL_CLIENT_ID");
        String clientSecret = System.getenv("PAYPAL_CLIENT_SECRET");

        if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
            return null;
        }

        String baseUrl = System.getenv("PAYPAL_BASE_URL");
        return new PayPalProperties(clientId, clientSecret,
            baseUrl == null || baseUrl.isBlank() ? SANDBOX : baseUrl, "",
            java.util.Set.of("USD", "EUR"), java.time.Duration.ofSeconds(10));
    }

    private static PayPalProperties requireCredentials() {
        PayPalProperties real = fromEnvironment();
        assumeTrue(real != null,
            "PAYPAL_CLIENT_ID / PAYPAL_CLIENT_SECRET are not in the environment, so the "
                + "live sandbox call is skipped. Run `set -a && source infra/.env && set +a` "
                + "to exercise it. CI has no credentials by design.");
        return real;
    }

    /**
     * TASK-104's expected result, against the real sandbox.
     *
     * Asserted on SHAPE, never on a value: the token changes every call, and an
     * assertion on its content would print it into a failure message.
     */
    @Test
    void theSandboxIssuesAnAccessToken() {
        PayPalProperties real = requireCredentials();

        String token = new PayPalTokenClient(RestClient.builder(), real).accessToken();

        assertThat(token)
            .as("PayPal returned a token, so the credentials in infra/.env are valid")
            .isNotBlank()
            .hasSizeGreaterThan(50);
    }

    /**
     * THE CACHE IS MEASURED BY COUNTING REQUESTS, AND THE FIRST VERSION OF THIS
     * TEST WAS WORTHLESS.
     *
     * It called `accessToken()` twice against the real sandbox and asserted the
     * two strings were equal. A break probe removed the cache entirely and the
     * test still passed — because **PayPal returns the SAME token for repeated
     * client-credentials calls within its validity window**. Comparing tokens
     * cannot distinguish a cache hit from a second round trip; only counting
     * requests can.
     *
     * So this uses a stub instead of PayPal, which is better in three ways: it
     * measures the property it names, it needs no credentials and therefore
     * **runs in CI**, and it can hand back two DIFFERENT tokens so a refetch is
     * visible rather than inferred.
     */
    @Test
    void theTokenIsFetchedOnceAndReused() {
        CountingPayPal stub = new CountingPayPal();
        PayPalTokenClient client = stub.client();

        String first = client.accessToken();
        String second = client.accessToken();

        assertThat(stub.requests)
            .as("a second call must not reach PayPal again")
            .hasValue(1);
        assertThat(second).isEqualTo(first);
    }

    /**
     * AND CONCURRENT CALLERS ON A COLD CACHE MAKE ONE REQUEST BETWEEN THEM.
     *
     * This is what the lock in `PayPalTokenClient` is for, and no
     * single-threaded test can see it — a break probe removing the re-check
     * inside the lock went UNCAUGHT until this existed.
     *
     * It is not a tuning concern. PayPal rate-limits the token endpoint, so N
     * checkouts arriving together on a cold cache can throttle themselves and
     * fail every one of those payments.
     */
    @Test
    void concurrentCallersOnAColdCacheFetchOnlyOnce() throws Exception {
        CountingPayPal stub = new CountingPayPal();
        PayPalTokenClient client = stub.client();

        int callers = 8;
        var start = new java.util.concurrent.CountDownLatch(1);
        var done = new java.util.concurrent.CountDownLatch(callers);
        var tokens = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

        /* Not try-with-resources: ExecutorService is AutoCloseable only from Java 19. */
        var pool = java.util.concurrent.Executors.newFixedThreadPool(callers);
        try {
            for (int i = 0; i < callers; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        tokens.add(client.accessToken());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }

            start.countDown();
            assertThat(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
                .as("every caller finished")
                .isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(stub.requests)
            .as("%d callers on a cold cache must share ONE fetch", callers)
            .hasValue(1);
        assertThat(tokens).as("and all of them get the same token").hasSize(1);
    }

    /**
     * A stub PayPal that counts token requests and never repeats a token.
     *
     * Distinct tokens are the point: if the client refetches, the second answer
     * DIFFERS, so a stale cache is visible rather than inferred. The real
     * sandbox hands back the same string either way, which is what made the
     * original test vacuous.
     */
    private static final class CountingPayPal {
        private final java.util.concurrent.atomic.AtomicInteger requests =
            new java.util.concurrent.atomic.AtomicInteger();

        PayPalTokenClient client() {
            RestClient.Builder builder = RestClient.builder()
                .requestFactory((uri, method) -> new StubRequest(requests));

            return new PayPalTokenClient(builder,
                new PayPalProperties("stub-id", "stub-secret", SANDBOX, "",
                    java.util.Set.of("USD", "EUR"), java.time.Duration.ofSeconds(10)));
        }
    }

    /** Answers the token endpoint with a fresh token and a long lifetime. */
    private record StubRequest(java.util.concurrent.atomic.AtomicInteger requests)
        implements org.springframework.http.client.ClientHttpRequest {

        @Override
        public org.springframework.http.HttpHeaders getHeaders() {
            return new org.springframework.http.HttpHeaders();
        }

        @Override
        public java.io.OutputStream getBody() {
            return java.io.OutputStream.nullOutputStream();
        }

        @Override
        public org.springframework.http.HttpMethod getMethod() {
            return org.springframework.http.HttpMethod.POST;
        }

        @Override
        public java.net.URI getURI() {
            return java.net.URI.create(SANDBOX + "/v1/oauth2/token");
        }

        @Override
        public java.util.Map<String, Object> getAttributes() {
            return new java.util.HashMap<>();
        }

        @Override
        public org.springframework.http.client.ClientHttpResponse execute() {
            int n = requests.incrementAndGet();

            /* A LONG lifetime, so the skew cannot expire it mid-test. */
            String json = "{\"access_token\":\"stub-token-" + n
                + "-0123456789012345678901234567890123456789\",\"expires_in\":32000}";

            return new org.springframework.mock.http.client.MockClientHttpResponse(
                json.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                org.springframework.http.HttpStatus.OK) {
                @Override
                public org.springframework.http.HttpHeaders getHeaders() {
                    org.springframework.http.HttpHeaders headers =
                        new org.springframework.http.HttpHeaders();
                    headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
                    return headers;
                }
            };
        }
    }

    /**
     * WRONG CREDENTIALS FAIL AS AN UPSTREAM PROBLEM, not as a raw HTTP error.
     *
     * This one needs no real credentials and so runs everywhere, including CI —
     * it is the only part of the live path CI can exercise. It matters because
     * the alternative is a `RestClientResponseException` escaping to the
     * caller, which `GlobalExceptionHandler` would render as a 500 rather than
     * the 503 an unreachable upstream deserves.
     *
     * It also pins that the failure message carries NO response body: PayPal
     * echoes the client id in some error payloads, and an exception message
     * ends up in logs that are less protected than `infra/.env`.
     */
    @Test
    void badCredentialsRaiseAnUpstreamFailureWithNothingLeaked() {
        PayPalProperties wrong = new PayPalProperties(
            "not-a-real-client-id", "not-a-real-secret", SANDBOX, "",
            java.util.Set.of("USD", "EUR"), java.time.Duration.ofSeconds(10));

        PayPalTokenClient client = new PayPalTokenClient(RestClient.builder(), wrong);

        org.assertj.core.api.Assertions.assertThatThrownBy(client::accessToken)
            .isInstanceOf(com.ministore.common.exception.UpstreamUnavailableException.class)
            .hasMessageNotContaining("not-a-real-client-id")
            .hasMessageNotContaining("not-a-real-secret");
    }
}
