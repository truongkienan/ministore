import { Component, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { PaymentService } from '../core/payment.service';

/**
 * Where PayPal sends the payer back to — TASK-129.
 *
 * ---------------------------------------------------------------------------
 * THIS PAGE 404'd DURING TASK-105's MANUAL CHECK, AND THAT WAS EXPECTED.
 * ---------------------------------------------------------------------------
 * `infra/paypal/sandbox-e2e.sh` warns that the browser will fail to reach
 * `localhost:4200/checkout/paypal/return` because the page did not exist yet.
 * This is it.
 *
 * ---------------------------------------------------------------------------
 * THE REDIRECT IS A HINT, NOT THE SOURCE OF TRUTH.
 * ---------------------------------------------------------------------------
 * PayPal appends `?token=<orderId>&PayerID=<payer>` on approval, and **neither
 * is trusted**. The order id comes from `sessionStorage`, written before the
 * shopper left, because a query parameter is attacker-controlled: a crafted
 * link could otherwise make a signed-in shopper capture somebody else's order.
 * The server checks ownership regardless, so the worst case is a refusal — but
 * not sending the wrong id at all is better than being refused.
 *
 * `PayerID` being present is what distinguishes approval from a cancel that
 * landed here by accident; the real confirmation is the capture call.
 *
 * ---------------------------------------------------------------------------
 * THREE OUTCOMES, AND THE MIDDLE ONE IS THE EASY MISTAKE.
 * ---------------------------------------------------------------------------
 * - `settled: true` — the money arrived. Paid.
 * - `settled: false` — PayPal accepted the capture and the funds have NOT
 *   moved. A bank-funded eCheck, which can still be denied days later. The
 *   shopper is told it is received and clearing, not that it succeeded.
 * - an error — the capture was refused, and the order stays unpaid.
 *
 * Treating the second as success is the defect the whole payment path is
 * arranged to avoid, and the one place a UI is most likely to reintroduce it.
 */
@Component({
  selector: 'app-paypal-return-page',
  imports: [RouterLink],
  template: `
    <section class="ftco-section">
      <div class="container">
        <div class="row justify-content-center">
          <div class="col-md-8 text-center">
            @if (state() === 'capturing') {
              <h2 class="mb-3">Confirming your payment…</h2>
              <p>Please do not close this page.</p>
            } @else if (state() === 'settled') {
              <h2 class="mb-3">Thank you — your payment is complete</h2>
              <p>We have received your payment and your order is confirmed.</p>
              <a class="btn btn-primary py-3 px-4" [routerLink]="orderLink()">
                View your order
              </a>
            } @else if (state() === 'clearing') {
              <h2 class="mb-3">Payment received — clearing</h2>
              <p>
                Your bank is still transferring the funds, which can take a few
                days. We will confirm your order as soon as the payment clears.
              </p>
              <a class="btn btn-primary py-3 px-4" [routerLink]="orderLink()">
                View your order
              </a>
            } @else {
              <h2 class="mb-3">We could not confirm your payment</h2>
              <p>{{ error() }}</p>
              <a class="btn btn-primary py-3 px-4" [routerLink]="orderLink()">
                View your order
              </a>
            }
          </div>
        </div>
      </div>
    </section>
  `,
})
export class PayPalReturnPage {
  /** Where the order id is parked while the shopper is away at PayPal. */
  static readonly ORDER_KEY = 'ministore.client.paypal.orderId';

  private readonly payments = inject(PaymentService);
  private readonly router = inject(Router);

  protected readonly state = signal<'capturing' | 'settled' | 'clearing' | 'failed'>(
    'capturing',
  );
  protected readonly error = signal('Please check your order, or try again.');

  private readonly orderId = sessionStorage.getItem(PayPalReturnPage.ORDER_KEY);

  constructor() {
    if (!this.orderId) {
      /*
       * No order in this session. Someone has opened the URL directly, or the
       * tab is not the one that started the payment. There is nothing to
       * capture and nothing to say beyond that.
       */
      this.state.set('failed');
      this.error.set(
        'We could not match this payment to an order in this browser. ' +
          'Please check your orders before trying again.',
      );
      return;
    }

    this.payments.capture(this.orderId).subscribe({
      next: (result) => {
        /*
         * The eCheck case. `settled` is the field; `status` alone would read
         * as a success for a payment whose money has not moved.
         */
        this.state.set(result.settled ? 'settled' : 'clearing');
        sessionStorage.removeItem(PayPalReturnPage.ORDER_KEY);
      },
      error: () => {
        /*
         * The order id is deliberately KEPT here. A capture can fail because
         * the shopper has not finished approving, and leaving the id lets a
         * retry work; it is cleared only once PayPal has given a verdict.
         */
        this.state.set('failed');
      },
    });
  }

  /** The order the shopper was paying for, or the list if it is unknown. */
  protected orderLink(): string[] {
    return this.orderId ? ['/orders', this.orderId] : ['/orders'];
  }
}
