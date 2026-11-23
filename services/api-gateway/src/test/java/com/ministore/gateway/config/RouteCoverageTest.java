package com.ministore.gateway.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * THE GATEWAY'S FIRST TEST, AND IT EXISTS BECAUSE THE SAME DEFECT LANDED
 * TWICE — TASK-125.
 *
 * TASK-144 found order-service unrouted: {@code ORDER_URI} had been in
 * {@code infra/.env} since Phase 9 with no route using it, so
 * {@code /api/v1/orders} answered 404 from the wrong service entirely
 * (Change Log v11.23). TASK-125 then found cart-service in exactly the same
 * state — {@code CART_URI} configured, no predicate, and
 * {@code /api/v1/cart/**} plus {@code /api/v1/wishlist/**} both 404 at the
 * gateway while the service served them perfectly on its own port.
 *
 * NEITHER WAS CATCHABLE BY ANY EXISTING TEST, and that is the point. Every
 * service's suite is a MockMvc test INSIDE that service, which by construction
 * never crosses the gateway. The gateway itself had no {@code src/test}
 * directory at all — zero coverage on the single component every request
 * passes through — even though {@code spring-boot-starter-test} was already
 * declared in its pom and unused.
 *
 * SO THIS ASSERTS THE PROPERTY THAT WAS VIOLATED, not the two instances of it:
 * every service URI the gateway is configured with must be reachable by some
 * route, and every public path prefix must resolve to the route that owns it.
 * A new service added with a URI and no predicate fails here rather than
 * failing silently in a browser months later.
 */
/*
 * NO @SpringBootTest, deliberately. Everything asserted here is static: the
 * route configuration is read from the yaml and the CORS bean is a plain
 * object. Starting the gateway's context would need a reachable JWKS endpoint
 * and would turn a millisecond check into a slow one, for no extra coverage.
 */
@DisplayName("every configured service is actually routed")
class RouteCoverageTest {

    /**
     * Read from the yaml rather than from the live route table.
     *
     * The route table resolves placeholders, so a route pointing at a
     * MISSPELLED property would appear perfectly healthy in it — the default
     * silently applies. The source text is where the property name is still
     * visible, which is the thing worth checking.
     */
    private static String routeConfiguration() throws IOException {
        return Files.readString(Path.of("src/main/resources/application.yml"));
    }

    /**
     * THE INVARIANT BOTH DEFECTS BROKE: a configured URI with no route.
     *
     * Both order-service and cart-service were discoverable exactly this way —
     * the property existed, nothing referenced it. Checking the direction that
     * failed, rather than the direction that happened to hold.
     */
    @Test
    void everyConfiguredServiceUriIsUsedByARoute() throws IOException {
        String yaml = routeConfiguration();

        Set<String> referenced = new java.util.HashSet<>();
        Matcher matcher = Pattern.compile("\\$\\{([A-Z_]+_URI)").matcher(yaml);
        while (matcher.find()) {
            referenced.add(matcher.group(1));
        }

        List<String> serviceUris = List.of(
            "CUSTOMER_AUTH_URI", "INTERNAL_IDENTITY_URI", "ADDRESS_URI", "CATALOG_URI",
            "INVENTORY_URI", "CUSTOMER_URI", "CART_URI", "ORDER_URI");

        List<String> unrouted = serviceUris.stream()
            .filter(uri -> !referenced.contains(uri))
            .collect(Collectors.toList());

        assertThat(unrouted)
            .as("these service URIs are configured but no route uses them, so their "
                + "endpoints answer 404 at the gateway while the service works on its own port")
            .isEmpty();
    }

    /**
     * One row per public prefix the client app calls. A service built, tested
     * green inside itself and left unreachable through the front door now
     * fails here.
     *
     * PAYMENT_URI IS DELIBERATELY ABSENT from the list above and from this one:
     * payment-service exposes no client-facing path yet — Q-007 gates
     * TASK-104 onwards — so it has nothing to route. Naming the omission
     * beats leaving a reader to wonder whether it was forgotten.
     */
    @ParameterizedTest
    @CsvSource({
        "/api/v1/auth/customers/login,  CUSTOMER_AUTH_URI",
        "/api/v1/shop/products,         CATALOG_URI",
        "/api/v1/cart/items,            CART_URI",
        "/api/v1/wishlist/items,        CART_URI",
        "/api/v1/customers/me,          CUSTOMER_URI",
        "/api/v1/orders/me,             ORDER_URI",
        "/api/v1/checkout,              ORDER_URI",
    })
    void everyPublicPrefixHasARoute(String path, String expectedUriProperty) throws IOException {
        String yaml = routeConfiguration();

        String prefix = path.substring(0, path.lastIndexOf('/'));

        assertThat(yaml)
            .as("no predicate covers %s, so it 404s at the gateway", path)
            .contains("Path=" + prefix);
        assertThat(yaml)
            .as("%s should be served by ${%s}", path, expectedUriProperty)
            .contains("${" + expectedUriProperty);
    }

    /**
     * X-Cart-Token MUST STAY CORS-EXPOSED — TASK-125.
     *
     * cart-service mints a guest-cart token and returns it in this response
     * header on the one request that creates it. A response header the browser
     * does not expose is INVISIBLE to JavaScript even though it arrives, so
     * dropping this entry makes every guest "add to cart" mint a cart the
     * client can never refer to again: the basket never accumulates past one
     * line, and nothing errors or logs. It works under curl and fails only in
     * a browser, which is why a test is worth more here than a comment.
     */
    @Test
    void exposesTheGuestCartTokenToTheBrowser() {
        var cors = new SecurityConfig().corsConfigurationSource()
            .getCorsConfiguration(new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/v1/cart"));

        assertThat(cors).isNotNull();
        assertThat(cors.getExposedHeaders())
            .as("an unexposed response header is invisible to browser JavaScript")
            .contains("X-Cart-Token", "X-Correlation-Id");
    }
}
