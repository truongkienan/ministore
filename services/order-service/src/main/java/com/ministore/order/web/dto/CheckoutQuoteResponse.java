package com.ministore.order.web.dto;

import com.ministore.order.domain.PaymentMethod;
import com.ministore.order.service.CheckoutQuote;

import java.util.List;

/**
 * What a validated checkout looks like to the client: every line priced
 * authoritatively, every total computed server-side, and the delivery address
 * resolved to the text that would be snapshotted onto the order.
 *
 * A separate record rather than returning CheckoutQuote. DTOs at API
 * boundaries — and the quote carries things a client has no business seeing or
 * acting on: customerId (it is the token subject, so echoing it tells the client
 * nothing it did not send), and each line's productId, which
 * database-design.md keeps for analytics and says is "never used to display an
 * order".
 *
 * Nothing here is an order. No order exists yet — TASK-092 creates it, and the
 * schema has no status for a quote.
 */
public record CheckoutQuoteResponse(

    List<QuotedLineResponse> lines,

    String currency,

    String subtotalAmount,

    /** Zero while shipping-service is deferred. See CheckoutQuote. */
    String shippingAmount,

    /** Zero while promotion-service is deferred. See CheckoutQuote. */
    String discountAmount,

    String totalAmount,

    /** The address as it would be frozen onto the order, not an id. */
    ShippingAddressResponse shippingAddress,

    PaymentMethod paymentMethod
) {

    public static CheckoutQuoteResponse from(CheckoutQuote quote) {
        return new CheckoutQuoteResponse(
            quote.lines().stream().map(QuotedLineResponse::from).toList(),
            quote.currency(),
            quote.subtotalAmount().toPlainString(),
            quote.shippingAmount().toPlainString(),
            quote.discountAmount().toPlainString(),
            quote.totalAmount().toPlainString(),
            new ShippingAddressResponse(
                quote.shippingRecipientName(),
                quote.shippingPhone(),
                quote.shippingLine1(),
                quote.shippingWardName(),
                quote.shippingProvinceName(),
                quote.shippingCountryName()),
            quote.paymentMethod());
    }

    /**
     * The six text fields that become the order's shipping_* columns.
     *
     * shipping_ward_code is NOT here: orders keeps it "for analytics only", and
     * a client that just chose the address already knows which one it picked.
     */
    public record ShippingAddressResponse(
        String recipientName,
        String phone,
        String line1,
        String wardName,
        String provinceName,
        String countryName
    ) {
    }
}
