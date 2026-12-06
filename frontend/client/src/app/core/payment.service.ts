import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { PAYMENT } from './api.config';

/** Where to send the payer, and the PayPal order behind it. */
export interface PayPalApproval {
  readonly payPalOrderId: string;
  readonly approvalUrl: string;
}

/**
 * Whether the money actually arrived.
 *
 * `settled` IS THE FIELD THAT MATTERS, and `status` alone is not enough. A
 * capture PayPal accepted but has not settled — a bank-funded eCheck — comes
 * back 200 with `settled: false`, and the shopper must be told "payment
 * received, awaiting clearance" rather than either success or failure.
 */
export interface CaptureResult {
  readonly status: string;
  readonly settled: boolean;
}

/**
 * The PayPal half of checkout — TASK-129.
 *
 * ---------------------------------------------------------------------------
 * THREE STEPS, AND THE MIDDLE ONE LEAVES THIS APPLICATION ENTIRELY.
 * ---------------------------------------------------------------------------
 * 1. `createApproval` — the server creates a PayPal order and returns where to
 *    send the payer.
 * 2. The browser goes to PayPal. **Nothing here runs while that happens**, and
 *    the shopper may never come back: they can close the tab, lose signal, or
 *    abandon the payment.
 * 3. `capture` — PayPal redirects to `/checkout/paypal/return`, and the return
 *    page asks the server to take the money.
 *
 * Step 2 is why the order already exists before any of this: it is created by
 * `/orders` first and sits unpaid. An order that only came into being on the
 * way back from PayPal would be lost by every abandoned payment, and a shopper
 * who paid and then lost their connection would have been charged for nothing.
 *
 * ---------------------------------------------------------------------------
 * THE RETURN URL IS VALIDATED SERVER-SIDE, SO IT MUST MATCH THE ORIGIN.
 * ---------------------------------------------------------------------------
 * `StorefrontProperties.isOwn` parses both sides and compares scheme, host and
 * port against `STOREFRONT_BASE_URL`. These URLs are built from
 * `window.location.origin` for that reason — a hard-coded `localhost:4200`
 * would be refused the moment the app is served from anywhere else.
 */
@Injectable({ providedIn: 'root' })
export class PaymentService {
  private readonly http = inject(HttpClient);

  /**
   * Ask the server for a PayPal approval link.
   *
   * Re-entrant on the server: calling it twice for one order returns the SAME
   * PayPal order rather than creating a second, so a shopper who reloads
   * checkout is sent back to the payment they already started.
   */
  createApproval(orderId: string): Observable<PayPalApproval> {
    return this.http.post<PayPalApproval>(PAYMENT.paypal(orderId), {
      returnUrl: `${window.location.origin}/checkout/paypal/return`,
      cancelUrl: `${window.location.origin}/checkout/paypal/cancel`,
    });
  }

  /**
   * Take the money for an approved order.
   *
   * Safe to call twice: the server holds a lock and returns the original
   * result rather than charging again, which matters because the return page
   * can be reloaded.
   */
  capture(orderId: string): Observable<CaptureResult> {
    return this.http.post<CaptureResult>(PAYMENT.capture(orderId), {});
  }
}
