package com.ministore.order.client;

import com.ministore.common.exception.UpstreamUnavailableException;
import com.ministore.order.client.dto.CartSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Reads the caller's cart from cart-service, TASK-091.
 *
 * Called with the CUSTOMER's propagated token, so /api/v1/cart resolves the cart
 * from the token subject exactly as it does for the storefront. order-service
 * never names a customer id; it asks for "my cart" on the customer's behalf,
 * which is why cart-service needed no new endpoint for checkout.
 *
 * service-communication.md: "Read the cart contents at checkout. Once per order."
 *
 * 503 on failure, like every other upstream on this path. There is no degraded
 * checkout — an order built from a cart we could not read would be an order for
 * the wrong things.
 */
public class CartClient {

    private static final Logger log = LoggerFactory.getLogger(CartClient.class);

    private final RestClient restClient;

    public CartClient(RestClient restClient) {
        this.restClient = restClient;
    }

    public CartSnapshot currentCart() {
        try {
            CartSnapshot snapshot = restClient.get()
                .uri("/api/v1/cart")
                .retrieve()
                .body(CartSnapshot.class);

            if (snapshot == null) {
                // Jackson 3 deserialises an absent body to null rather than
                // throwing, so this is reachable and would otherwise surface as
                // an NPE deep in the validator.
                throw new IllegalStateException("cart-service returned no body");
            }

            return snapshot;

        } catch (RestClientException | IllegalStateException ex) {
            log.error("Could not read the cart from cart-service: {}", ex.getMessage());
            throw new UpstreamUnavailableException(
                "Your cart is unavailable; please try again shortly.");
        }
    }
}
