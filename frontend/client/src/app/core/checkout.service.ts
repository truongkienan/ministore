import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, tap } from 'rxjs';
import { CHECKOUT } from './api.config';
import { CheckoutQuote, CheckoutRequest, ExpectedPrice, OrderResponse } from './checkout.types';
import { CartLine } from './cart.types';
import { CartService } from './cart.service';

/**
 * PAYPAL IS OFFERED BUT DISABLED, and this is the reasoning behind that.
 *
 * `PaymentMethod` accepts both values and order-service would create the order
 * happily — but **TASK-104 is Blocked on Q-007** and TASK-105 is not started,
 * so payment-service can do Cash on Delivery (TASK-103) and nothing else. An
 * order placed as PAYPAL would sit in PENDING waiting for a `PaymentSucceeded`
 * that nothing in the system can emit, and TASK-129, the client's PayPal flow,
 * is blocked behind the same chain.
 *
 * So the control is rendered and disabled rather than omitted: the shopper sees
 * the intended choice, cannot create an unpayable order, and TASK-129 enables
 * it by deleting an attribute rather than building a control.
 *
 * ---------------------------------------------------------------------------
 * TRUE SINCE TASK-129, AND THE WHOLE CHAIN BEHIND IT IS NOW BUILT.
 * ---------------------------------------------------------------------------
 * Q-007 was answered in TASK-104, TASK-105 added create and capture, TASK-106
 * the verified webhook and TASK-107 the outbox events — so a PayPal order no
 * longer waits for a `PaymentSucceeded` nothing can emit. Flipping this is
 * what the comment above promised: a constant, not a control.
 */
export const PAYPAL_AVAILABLE = true;

/**
 * Checkout — TASK-128.
 *
 * TWO CALLS, ONE REQUEST SHAPE: `/checkout/preview` prices without persisting
 * and `/orders` commits, both taking `CheckoutRequest`, because "creating an
 * order is the same decision as previewing it, committed".
 */
@Injectable({ providedIn: 'root' })
export class CheckoutService {
  private readonly http = inject(HttpClient);
  private readonly cart = inject(CartService);

  /**
   * The prices to echo back, taken from the cart the shopper just saw.
   *
   * THE STRINGS ARE PASSED THROUGH UNTOUCHED. `unitPrice` arrives as
   * "125.5000" and is compared server-side against catalog's value with
   * `compareTo` rather than `equals` — v9.7 records that mattering in practice,
   * because catalog's REST API reports 125.5 while the proto carries 125.5000.
   * Parsing and re-rendering here would risk producing a scale the comparison
   * reads differently.
   */
  static expectedPricesFrom(lines: readonly CartLine[]): ExpectedPrice[] {
    return lines.map((line) => ({ variantId: line.variantId, unitPrice: line.unitPrice }));
  }

  /** Prices the order without creating anything. Persists nothing (v9.7). */
  preview(request: CheckoutRequest): Observable<CheckoutQuote> {
    return this.http.post<CheckoutQuote>(CHECKOUT.preview, request);
  }

  /**
   * Places the order.
   *
   * THE `Idempotency-Key` HEADER IS REQUIRED AND THE TASK DESCRIPTION NEVER
   * MENTIONS IT — TASK-092 "adds an idempotency key the task description does
   * not ask for". Probed: omitting it is a **400 BAD_REQUEST** whose message,
   * "The request could not be processed as sent.", does not name the header at
   * all, so a client that forgets it gets no hint.
   *
   * **201 WHEN AN ORDER IS CREATED, 200 WHEN THAT KEY ALREADY PRODUCED ONE** —
   * both probed, with an identical body either way. So a 200 is a SUCCESS, not
   * a no-op: treating only 201 as success would show a shopper an error for an
   * order that exists.
   *
   * THE CALLER SUPPLIES THE KEY so that a retry reuses it. Generating one here
   * would mint a fresh key per attempt, which is precisely the opposite of
   * what idempotency is for — two taps on "Place order" would become two
   * orders.
   *
   * THE CART IS RE-READ AFTERWARDS because order-service clears it on commit
   * ("clear the cart only after the order commits", TASK-092) — verified live,
   * the cart went to zero. Without this the header badge keeps the old count
   * on the confirmation page.
   */
  placeOrder(idempotencyKey: string, request: CheckoutRequest): Observable<OrderResponse> {
    return this.http
      .post<OrderResponse>(CHECKOUT.orders, request, {
        headers: { 'Idempotency-Key': idempotencyKey },
      })
      .pipe(tap(() => this.cart.load().subscribe({ error: () => undefined })));
  }
}

/**
 * A key for one checkout attempt, stable across retries.
 *
 * `crypto.randomUUID()` is 36 characters, inside the server's 64-character
 * limit. It is generated once when the shopper reaches the summary and reused
 * for every attempt, which is what makes a double-tap return the SAME order
 * with a 200 rather than creating a second one.
 */
export function newIdempotencyKey(): string {
  return crypto.randomUUID();
}
