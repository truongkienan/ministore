package com.ministore.order.web.dto;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.OrderStatusHistory;
import com.ministore.order.domain.PaymentMethod;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One order as the dashboard sees it, TASK-096.
 *
 * Carries the TIMELINE, unlike the customer's detail endpoint, which has a
 * separate /tracking sub-resource for it. Two reasons. A staff member opening an
 * order is almost always answering a question about its history — "why is this
 * still PENDING", "who cancelled it" — so a second round trip is a second round
 * trip on every view. And it is the only place internalNote is readable at all.
 *
 * Carries the SHIPPING ADDRESS and the customer's email, name and phone. That is
 * a privacy decision, not an oversight: a support agent who cannot see the
 * delivery address cannot answer "where is my parcel", which is the question
 * this endpoint exists to serve. The consequence is that `order:read` is enough
 * to read a named person's address and phone number, so that permission is not
 * one to hand out broadly — recorded here because the task description does not
 * say it.
 *
 * No idempotencyKey. It is checkout plumbing, means nothing to a staff member,
 * and publishing it would let a dashboard user replay a customer's submission.
 *
 * Money as decimal strings, consistently with every other response and event.
 */
public record InternalOrderDetailResponse(
    UUID id,
    String orderNumber,
    OrderStatus status,
    PaymentMethod paymentMethod,
    UUID customerId,
    String customerEmail,
    String customerName,
    String currency,
    String subtotalAmount,
    String shippingAmount,
    String discountAmount,
    String totalAmount,
    List<QuotedLineResponse> lines,
    CheckoutQuoteResponse.ShippingAddressResponse shippingAddress,
    List<InternalStatusHistoryResponse> timeline,
    Instant placedAt,
    Instant updatedAt
) {

    /**
     * @param order   must have been loaded with its items — findByIdWithItems.
     *                open-in-view is false, so a lazy collection here throws
     *                LazyInitializationException once this leaves the
     *                transaction.
     * @param history oldest first, as findByOrderIdOrderByCreatedAtAsc returns
     *                it; the order is the index's, not a sort applied here
     */
    public static InternalOrderDetailResponse of(Order order, List<OrderStatusHistory> history) {
        return new InternalOrderDetailResponse(
            order.getId(),
            order.getOrderNumber(),
            order.getStatus(),
            order.getPaymentMethod(),
            order.getCustomerId(),
            order.getCustomerEmail(),
            order.getCustomerName(),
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
            history.stream().map(InternalStatusHistoryResponse::from).toList(),
            order.getPlacedAt(),
            order.getUpdatedAt());
    }
}
