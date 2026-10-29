package com.ministore.order.web.dto;

import com.ministore.order.service.QuotedLine;

import java.util.UUID;

/**
 * One priced line, as the client sees it.
 *
 * Money as decimal STRINGS, not numbers. JSON has one numeric type and most
 * clients parse it as a double, which cannot represent 0.1 exactly — the cart
 * and both protos carry prices the same way for the same reason.
 */
public record QuotedLineResponse(
    UUID variantId,
    String sku,
    String productName,
    String variantName,
    String unitCode,
    String unitPrice,
    int quantity,
    String lineTotal
) {

    public static QuotedLineResponse from(QuotedLine line) {
        return new QuotedLineResponse(
            line.variantId(),
            line.sku(),
            line.productName(),
            line.variantName(),
            line.unitCode(),
            line.unitPrice().toPlainString(),
            line.quantity(),
            line.lineTotal().toPlainString());
    }

    // productId is deliberately absent. database-design.md keeps it on
    // order_items "for analytics, no FK" and "never used to display an order",
    // so putting it in a client response would contradict its own purpose.
}
