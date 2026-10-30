package com.ministore.cart.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.UUID;

/**
 * What cart-service reads from an OrderCreated payload.
 *
 * A deliberate SUBSET — three fields of eleven. The cart does not care what was
 * ordered, what it cost, or where it is going; it only needs to know whose cart
 * to clear. orderId and orderNumber are kept for the log line, because "cleared
 * a cart" with no order to attribute it to is not a useful record.
 *
 * Local to cart-service, not shared with order-service. Services do not share
 * DTO classes here: the published contract is kafka-events.md, and a consumer
 * reading three fields should not recompile when the producer adds a fourth.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderPayload(
    UUID orderId,
    String orderNumber,
    UUID customerId
) {
}
