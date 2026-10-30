package com.ministore.order.web.dto;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.PaymentMethod;

import java.time.Instant;
import java.util.List;

/**
 * A created order, as the client sees it.
 *
 * Adds what only exists once the order is real — id, orderNumber, status,
 * placedAt — to the figures the preview already showed. The address comes back
 * as text, never as an id, because the order holds no address id at all.
 *
 * Money as decimal strings, consistently with the preview and the events.
 */
public record OrderResponse(
    java.util.UUID id,
    String orderNumber,
    OrderStatus status,
    PaymentMethod paymentMethod,
    String currency,
    String subtotalAmount,
    String shippingAmount,
    String discountAmount,
    String totalAmount,
    List<QuotedLineResponse> lines,
    CheckoutQuoteResponse.ShippingAddressResponse shippingAddress,
    Instant placedAt
) {

    public static OrderResponse from(Order order) {
        return new OrderResponse(
            order.getId(),
            order.getOrderNumber(),
            order.getStatus(),
            order.getPaymentMethod(),
            order.getCurrency(),
            order.getSubtotalAmount().toPlainString(),
            order.getShippingAmount().toPlainString(),
            order.getDiscountAmount().toPlainString(),
            order.getTotalAmount().toPlainString(),
            order.getItems().stream()
                .map(item -> new QuotedLineResponse(
                    item.getVariantId(),
                    item.getSku(),
                    item.getProductName(),
                    item.getVariantName(),
                    item.getUnitCode(),
                    item.getUnitPrice().toPlainString(),
                    item.getQuantity(),
                    item.getLineTotal().toPlainString()))
                .toList(),
            new CheckoutQuoteResponse.ShippingAddressResponse(
                order.getShippingRecipientName(),
                order.getShippingPhone(),
                order.getShippingLine1(),
                order.getShippingWardName(),
                order.getShippingProvinceName(),
                order.getShippingCountryName()),
            order.getPlacedAt());
    }
}
