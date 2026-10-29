package com.ministore.order;

import com.ministore.common.exception.AuthenticationRequiredException;
import com.ministore.order.client.CartClient;
import com.ministore.order.client.CustomerClient;
import com.ministore.order.client.CustomerTokenPropagationInterceptor;
import com.ministore.order.client.dto.CartSnapshot;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.client.RestClient;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Q-003's propagation half, on the wire — TASK-091.
 *
 * Q-003 was resolved on 2026-09-21: "propagate the user token for user-initiated
 * calls, dedicated service token for event-driven and background work." Every
 * internal call built since then has been the second kind, so until now the
 * first half had no implementation and nothing to test.
 *
 * CheckoutApiTest mocks the clients, which means it never produces an HTTP
 * request and cannot see a header. This one uses a real server for exactly that
 * reason — the same gap ServiceTokenFlowTest was written to close for the
 * service token, and the same lesson: a credential that is assumed to travel is
 * not a credential known to travel.
 *
 * No Spring context. Both clients take their dependencies by constructor, so a
 * real HTTP server and a hand-populated SecurityContextHolder are enough, and
 * the test runs in milliseconds.
 */
class TokenPropagationTest {

    private HttpServer upstream;
    private final AtomicReference<String> observedAuthorization = new AtomicReference<>();

    @BeforeEach
    void startUpstream() throws Exception {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        upstream.createContext("/", exchange -> {
            observedAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));

            // Path-aware, because the addresses endpoint returns an ARRAY and
            // the cart an object. One body for both would fail deserialisation
            // and the failure would look like a propagation bug.
            String json = exchange.getRequestURI().getPath().endsWith("/addresses")
                ? "[]"
                : "{\"lines\":[],\"unknownVariantIds\":[],\"currency\":null}";

            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        upstream.start();
    }

    @AfterEach
    void stopUpstreamAndClearContext() {
        upstream.stop(0);
        SecurityContextHolder.clearContext();
    }

    /**
     * The assertion this test exists for: the CALLER's own token reaches the
     * upstream, unchanged, as a Bearer credential. That is what lets
     * cart-service resolve "my cart" from the token subject and makes a separate
     * internal endpoint taking a customer id unnecessary.
     */
    @Test
    void theCustomersOwnTokenTravelsToTheUpstream() {
        authenticateAs("header.payload.signature");

        cartClient().currentCart();

        assertThat(observedAuthorization.get()).isEqualTo("Bearer header.payload.signature");
    }

    @Test
    void theSameTokenIsUsedForCustomerServiceToo() {
        authenticateAs("second.token.value");

        customerClient().myAddresses();

        assertThat(observedAuthorization.get()).isEqualTo("Bearer second.token.value");
    }

    /**
     * Refusing to call anonymously is the point, not a nicety.
     *
     * cart-service's /api/v1/cart is deliberately permitAll so guest carts work,
     * so an unauthenticated call there would SUCCEED and return a different,
     * empty cart. Checkout would then validate nothing and price an order for no
     * items. A 401 is far better than that, and the failure must happen before
     * the request leaves — which is why the assertion below checks the upstream
     * saw nothing at all.
     */
    @Test
    void withNoAuthenticationTheCallIsRefusedRatherThanSentAnonymously() {
        SecurityContextHolder.clearContext();

        // 401, NOT 503 — and this test originally asserted 503, which was wrong.
        // CartClient catches RestClientException and IllegalStateException to
        // turn transport problems into UpstreamUnavailableException, and
        // AuthenticationRequiredException is neither, so it propagates
        // unwrapped. That is the better outcome: a missing token is an
        // authentication problem, and reporting it as a dependency outage would
        // send whoever is debugging it to the wrong service entirely.
        assertThatThrownBy(() -> cartClient().currentCart())
            .isInstanceOf(AuthenticationRequiredException.class);

        // Nothing left the process. The refusal happens in the interceptor,
        // before the request is executed.
        assertThat(observedAuthorization.get()).isNull();
    }

    /**
     * The same refusal asserted one layer down, against the interceptor alone.
     *
     * Kept alongside the test above rather than folded into it: that one pins
     * what a CALLER sees through CartClient's catch blocks, this one pins where
     * the exception originates. If someone later widens that catch to
     * Exception, the test above would start failing and this one would not —
     * which is exactly the information needed to tell a deliberate change from
     * an accidental one.
     */
    @Test
    void theInterceptorItselfRaisesAuthenticationRequired() {
        SecurityContextHolder.clearContext();

        RestClient client = RestClient.builder()
            .baseUrl("http://127.0.0.1:" + upstream.getAddress().getPort())
            .requestInterceptor(new CustomerTokenPropagationInterceptor())
            .build();

        assertThatThrownBy(() -> client.get().uri("/api/v1/cart").retrieve().body(String.class))
            .isInstanceOf(AuthenticationRequiredException.class);
    }

    /**
     * An empty cart deserialises rather than exploding. The body above has
     * `"currency":null`, which is what cart-service really returns for an empty
     * cart — and Jackson 3 maps a missing or null field to null rather than
     * throwing, so a record with a primitive there would have failed instead.
     */
    @Test
    void anEmptyCartBodyDeserialisesIntoTheLocalSubsetRecord() {
        authenticateAs("header.payload.signature");

        CartSnapshot cart = cartClient().currentCart();

        assertThat(cart.isEmpty()).isTrue();
        assertThat(cart.hasUnknownVariants()).isFalse();
        assertThat(cart.currency()).isNull();
    }

    // ----------------------------------------------------------- the fixtures

    private void authenticateAs(String tokenValue) {
        Jwt jwt = Jwt.withTokenValue(tokenValue)
            .header("alg", "RS256")
            .subject("11111111-1111-1111-1111-111111111111")
            .claim("typ", "access")
            .build();

        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private CartClient cartClient() {
        return new CartClient(upstreamClient());
    }

    private CustomerClient customerClient() {
        return new CustomerClient(upstreamClient());
    }

    private RestClient upstreamClient() {
        return RestClient.builder()
            .baseUrl("http://127.0.0.1:" + upstream.getAddress().getPort())
            .requestInterceptor(new CustomerTokenPropagationInterceptor())
            .build();
    }
}
