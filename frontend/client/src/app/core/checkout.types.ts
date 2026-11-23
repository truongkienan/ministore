/**
 * order-service's checkout and order shapes — TASK-128, from live responses.
 */

/** COD only in practice: see checkout.service.ts on why PAYPAL is offered disabled. */
export type PaymentMethod = 'COD' | 'PAYPAL';

/**
 * What the client believes one line costs.
 *
 * NOT TRUSTED AS A PRICE. The server's own words: "It is compared against
 * catalog's authoritative value and never used in any calculation. If it
 * disagrees, checkout is refused with PRICE_CHANGED and the client re-renders;
 * it can never make the order cheaper."
 *
 * REQUIRED AND NON-EMPTY — probed: an empty array is a 400 VALIDATION_FAILED
 * with a fieldError on `expectedPrices`, because "an optional staleness check
 * is a staleness check a client can skip, and this one guards the number the
 * customer agreed to pay."
 *
 * `unitPrice` is the decimal STRING the cart gave, passed through untouched.
 * Parsing it to a number to echo it back would risk re-rendering it at a scale
 * the server reads as a different value.
 */
export interface ExpectedPrice {
  readonly variantId: string;
  readonly unitPrice: string;
}

/**
 * Everything checkout accepts — and note how little that is.
 *
 * No customer id (the token subject), no quantities or variant ids (the cart),
 * no currency, no names, no totals. The server's comment: "there is no field
 * here a client could alter to change what it is charged." The same shape
 * serves preview and creation, because "creating an order is the same decision
 * as previewing it, committed".
 */
export interface CheckoutRequest {
  readonly addressId: string;
  readonly paymentMethod: PaymentMethod;
  readonly expectedPrices: readonly ExpectedPrice[];
}

export interface QuoteLine {
  readonly variantId: string;
  readonly sku: string;
  readonly productName: string;
  readonly variantName: string;
  readonly unitCode: string;
  readonly unitPrice: string;
  readonly quantity: number;
  readonly lineTotal: string;
}

/** Names only, no codes — the server resolved them on write. */
export interface QuoteAddress {
  readonly recipientName: string;
  readonly phone: string;
  readonly line1: string;
  readonly wardName: string;
  readonly provinceName: string;
  readonly countryName: string;
}

/**
 * The priced quote.
 *
 * IT CARRIES THE FOUR-LINE BREAKDOWN THE CART COULD NOT — subtotal, shipping,
 * discount and total — and **two of them are structurally zero**. v9.7:
 * "Shipping and discount are zero by recorded decision, not omission —
 * architecture.md defers shipping-service and promotion-service", and
 * `total = subtotal + shipping − discount` is written out so giving either a
 * real value is a one-line change. Probed: both come back "0.0000".
 *
 * So unlike TASK-126's cart page, which had one number and four template
 * lines, here all four exist — and the page shows them, because a zero
 * delivery charge is information a shopper wants before they commit.
 */
export interface CheckoutQuote {
  readonly lines: readonly QuoteLine[];
  readonly currency: string;
  readonly subtotalAmount: string;
  readonly shippingAmount: string;
  readonly discountAmount: string;
  readonly totalAmount: string;
  readonly shippingAddress: QuoteAddress;
  readonly paymentMethod: PaymentMethod;
}

/** A placed order. `orderNumber` is the human reference, e.g. MS-20261123-0001. */
export interface OrderResponse {
  readonly id: string;
  readonly orderNumber: string;
  readonly status: string;
  readonly paymentMethod: PaymentMethod;
  readonly currency: string;
  readonly subtotalAmount: string;
  readonly shippingAmount: string;
  readonly discountAmount: string;
  readonly totalAmount: string;
  readonly lines: readonly QuoteLine[];
  readonly shippingAddress: QuoteAddress;
  readonly placedAt: string;
}

/**
 * The eight ways checkout refuses, each confirmed in order-service's source
 * and two of them probed live.
 *
 * THEY ARE 409s, NOT 400s — probed: `NO_ADDRESS_ON_FILE` and `PRICE_CHANGED`
 * both come back 409. So a page branching on the status rather than the code
 * cannot tell them from any other conflict.
 *
 * `NO_ADDRESS_ON_FILE` is deliberately distinct from `ADDRESS_NOT_OWNED`
 * "because the remedy differs" (v9.7).
 */
export const CHECKOUT_REJECTIONS = [
  'CART_EMPTY',
  'CART_HAS_UNKNOWN_ITEMS',
  'NO_ADDRESS_ON_FILE',
  'ADDRESS_NOT_OWNED',
  'ITEM_NOT_PURCHASABLE',
  'CURRENCY_MISMATCH',
  'PRICE_CHANGED',
  'INSUFFICIENT_STOCK',
] as const;

export type CheckoutRejection = (typeof CHECKOUT_REJECTIONS)[number];
