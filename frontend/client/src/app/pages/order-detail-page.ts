import { Component, computed, input } from '@angular/core';
import { HttpErrorResponse, httpResource } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { CHECKOUT } from '../core/api.config';
import { OrderResponse } from '../core/checkout.types';
import { OrderTracking, TrackingEvent } from '../core/order.types';
import { formatPrice } from '../core/money';
import { codeFor, messageFor } from '../core/api-error';
import { ScrollReveal } from '../shared/scroll-reveal';

/**
 * One order, with its tracking timeline — TASK-130.
 *
 * TWO CALLS, NOT ONE, AND DELIBERATELY SO. The tracking payload carries "no
 * amounts, no lines, no address… This is 'where is my order', not a second
 * rendering of the detail endpoint" — the server declined to duplicate
 * TASK-094's response "because duplicating it here would mean two endpoints to
 * keep in step". A page showing both therefore asks for both.
 *
 * THE CURRENT STATUS COMES FROM THE TRACKING PAYLOAD, NOT FROM THE LAST
 * TIMELINE ENTRY. The server carries `currentStatus` separately even though
 * the last entry's `toStatus` is the same value, and says why: "A client
 * should not have to read the last element of a list to answer 'where is my
 * order' — and if the timeline were ever empty, deriving the status from it
 * would give nothing."
 *
 * A FOREIGN *OR NONEXISTENT* ORDER IS A 403 `ORDER_NOT_OWNED` — both probed,
 * and indistinguishable. So this page cannot tell "someone else's order" from
 * "no such order", and must not imply which. It is the same privacy property
 * address-service reaches with a 404 (v7.2), by a different status: since the
 * 403 is also returned for an id that does not exist, it confirms nothing.
 *
 * BUILT WITHOUT ITS DECLARED DEPENDENCY ON TASK-129 — v11.38 records that
 * break. Nothing here needs anything PayPal provides.
 */
@Component({
  selector: 'app-order-detail-page',
  imports: [RouterLink, ScrollReveal],
  templateUrl: './order-detail-page.html',
})
export class OrderDetailPage {
  readonly id = input.required<string>();

  protected readonly order = httpResource<OrderResponse>(
    () => `${CHECKOUT.orders}/${encodeURIComponent(this.id())}`,
  );

  protected readonly tracking = httpResource<OrderTracking>(
    () => `${CHECKOUT.orders}/${encodeURIComponent(this.id())}/tracking`,
  );

  /** hasValue(), never value()?. — reading an errored resource THROWS (v11.34). */
  protected readonly detail = computed<OrderResponse | null>(() =>
    this.order.hasValue() ? this.order.value() : null,
  );

  protected readonly timeline = computed<readonly TrackingEvent[]>(() =>
    this.tracking.hasValue() ? this.tracking.value().timeline : [],
  );

  /** From the payload's own field, not the last timeline entry. */
  protected readonly currentStatus = computed<string | null>(() =>
    this.tracking.hasValue() ? this.tracking.value().currentStatus : null,
  );

  protected readonly loading = computed(() => this.order.isLoading() || this.tracking.isLoading());

  /**
   * A 403 is the "not yours or no such order" answer, and gets its own state
   * because the remedy is different from a transient failure: there is nothing
   * to retry.
   */
  protected readonly notYours = computed(() => {
    const error = this.order.error();
    return error instanceof HttpErrorResponse && codeFor(error) === 'ORDER_NOT_OWNED';
  });

  protected readonly errorMessage = computed(() => {
    const error = this.order.error() ?? this.tracking.error();
    if (error === undefined || this.notYours()) {
      return null;
    }
    return error instanceof HttpErrorResponse
      ? messageFor(error)
      : 'Something went wrong. Please try again.';
  });

  protected money(amount: string, currency: string): string {
    return formatPrice(Number(amount), currency);
  }

  protected at(instant: string): string {
    return new Date(instant).toLocaleString();
  }

  /**
   * How to describe who moved the order.
   *
   * THE SERVER HAS ALREADY COARSENED THIS, and the reason matters: a raw
   * internal user id "would tell a customer which employee touched their
   * order". What survives is the distinction a customer needs — "seeing
   * CANCELLED, they want to know whether THEY cancelled it or we did" — so
   * these three words are all there is to say, and inventing a name would be
   * inventing a fact.
   */
  protected actor(event: TrackingEvent): string {
    switch (event.changedBy) {
      case 'CUSTOMER':
        return 'by you';
      case 'STAFF':
        return 'by our team';
      default:
        return 'automatically';
    }
  }

  /** The first entry has no predecessor — `fromStatus` is null (probed). */
  protected isFirst(event: TrackingEvent): boolean {
    return event.fromStatus === null;
  }
}
