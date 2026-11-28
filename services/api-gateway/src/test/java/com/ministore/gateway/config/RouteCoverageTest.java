package com.ministore.gateway.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
     * EVERY SPECIFIC INTERNAL PREFIX IS DECLARED BEFORE THE CATCH-ALL — TASK-205.
     *
     * Spring Cloud Gateway matches routes in DECLARATION ORDER and the first
     * match wins, so `Path=/api/v1/internal/**` swallows anything more specific
     * declared after it. The request then reaches internal-identity-service,
     * which does not serve it, and the dashboard gets a 404 from the wrong
     * service while the right one answers perfectly on its own port.
     *
     * THAT IS NOT HYPOTHETICAL: v11.23 records exactly this for
     * `/api/v1/internal/orders`, and the comments beside those routes warn
     * about it. The warning was all there was — and a break probe for TASK-205
     * showed the two tests above CANNOT see this failure. `CUSTOMER_URI` stays
     * referenced by the customer-profile route, so deleting the internal one
     * leaves every URI "used"; and the prefix table covers client-facing paths
     * only, because internal ones are not what the client app calls.
     *
     * So this reads the ORDER rather than the presence. It is deliberately
     * general: any future `/api/v1/internal/<service>/**` route is covered the
     * moment it is added, with no list to keep in step.
     *
     * The yaml is read as TEXT, like the tests above, and for the same reason
     * their comments give: the resolved route table substitutes placeholders, so
     * a MISSPELLED property name looks perfectly healthy in it.
     *
     * PREDICATE LINES ONLY, AND THE FIRST VERSION DID NOT DO THAT. It searched
     * the whole file and failed on a correct configuration, because the COMMENTS
     * beside these routes quote the catch-all they warn about — "internal-api's
     * Path=/api/v1/internal/** would otherwise swallow..." — and that mention
     * came before every real predicate. A class named in a comment is not a
     * usage and a path named in a comment is not a route; TASK-206 hit the same
     * shape twice in its icon and reveal-coverage scanners, which is why this
     * reads `internalPredicates()` rather than the raw text.
     */
    @Test
    void everySpecificInternalPrefixIsDeclaredBeforeTheCatchAll() throws IOException {
        List<String> predicates = internalPredicates();

        int catchAllAt = predicates.indexOf("/api/v1/internal/**");

        assertThat(catchAllAt)
            .as("the broad internal-api predicate has gone; this test needs rewriting")
            .isGreaterThan(-1);

        assertThat(predicates.subList(catchAllAt + 1, predicates.size()))
            .as("declared AFTER /api/v1/internal/**, so the catch-all swallows them "
                + "and they 404 from internal-identity-service")
            .isEmpty();
    }

    /**
     * NOT VACUOUS. If the parse found nothing, the assertion above would pass
     * for every possible configuration — the failure v11.41 recorded for a
     * check that could not read its input.
     */
    @Test
    void theInternalPrefixCheckActuallyFindsSomePrefixes() throws IOException {
        // orders (v11.23) and customers (TASK-205) at the time of writing, plus
        // the catch-all itself.
        assertThat(internalPredicates())
            .as("no internal predicate was parsed, so the order check proves nothing")
            .contains("/api/v1/internal/orders/**", "/api/v1/internal/customers/**")
            .hasSizeGreaterThanOrEqualTo(3);
    }

    /**
     * Every `/api/v1/internal/...` predicate, in DECLARATION ORDER.
     *
     * A line is a predicate only if its trimmed form begins `- Path=`, which is
     * what keeps comments out. Deliberately not a yaml parse: these tests read
     * the file as text on purpose — see the comment above.
     */
    private static List<String> internalPredicates() throws IOException {
        List<String> paths = new ArrayList<>();

        for (String line : routeConfiguration().split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("- Path=/api/v1/internal/")) {
                paths.add(trimmed.substring("- Path=".length()));
            }
        }

        return paths;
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
