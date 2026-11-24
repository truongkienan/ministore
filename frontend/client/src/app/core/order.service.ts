import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { CHECKOUT } from './api.config';
import { PageResponse } from './shop.types';
import { OrderResponse } from './checkout.types';
import { ORDER_STATUSES, OrderStatus, OrderSummary, OrderTracking } from './order.types';

/** order-service's default, probed. The shop uses 12; this is 20. */
export const ORDERS_PAGE_SIZE = 20;

/**
 * A customer's own orders — TASK-130.
 *
 * THE PATHS HANG OFF `CHECKOUT.orders`, which is `/api/v1/orders`, because the
 * server deliberately shares one resource: "creating an order and listing your
 * orders are the same resource, and splitting them across two paths would mean
 * the storefront learning two."
 *
 * EVERY ENDPOINT AUTHORIZES BY OWNERSHIP AGAINST THE TOKEN SUBJECT, with no
 * customer id in any path — "the caller cannot name whose orders to read, so
 * there is no parameter to tamper with". A customer token carries no
 * authorities at all, which is why there is no permission to check.
 *
 * A FOREIGN *OR NONEXISTENT* ORDER IS A 403 `ORDER_NOT_OWNED` — both probed,
 * and they are indistinguishable. That is the same privacy property
 * address-service achieves with a 404 (v7.2, "refuses to confirm it exists"),
 * reached by a different status: because the 403 is also returned for an id
 * that does not exist, it confirms nothing either.
 */
@Injectable({ providedIn: 'root' })
export class OrderService {
  private readonly http = inject(HttpClient);

  /**
   * One page of the caller's history, optionally filtered.
   *
   * THE STATUS IS VALIDATED BEFORE IT LEAVES. It binds to a Spring enum, so an
   * unrecognised value is refused before any handler runs — probed:
   * `?status=NONSENSE` is a 400 whose message names neither the parameter nor
   * the allowed values. Since the filter can arrive from a URL a shopper can
   * edit, an unknown value is dropped rather than forwarded into an error they
   * did not cause and cannot read.
   *
   * THE PARAMETER IS OMITTED RATHER THAN BLANKED for "all", the same rule the
   * shop's `sort` needed (v11.33): the server treats absence as no filter, and
   * `status=` would be an empty enum value rather than a missing one.
   */
  listMine(
    status: string | null,
    page: number,
    size = ORDERS_PAGE_SIZE,
  ): Observable<PageResponse<OrderSummary>> {
    const params: Record<string, string | number> = { page, size };
    if (status !== null && (ORDER_STATUSES as readonly string[]).includes(status)) {
      params['status'] = status;
    }

    return this.http.get<PageResponse<OrderSummary>>(CHECKOUT.orders, { params });
  }

  /** The full order, lines and address included — the same record checkout returned. */
  detail(orderId: string): Observable<OrderResponse> {
    return this.http.get<OrderResponse>(`${CHECKOUT.orders}/${encodeURIComponent(orderId)}`);
  }

  /**
   * The timeline. A SEPARATE CALL from `detail`, and deliberately so: the
   * tracking payload carries "no amounts, no lines, no address… This is 'where
   * is my order', not a second rendering of the detail endpoint." A page
   * showing both therefore makes both calls.
   */
  tracking(orderId: string): Observable<OrderTracking> {
    return this.http.get<OrderTracking>(
      `${CHECKOUT.orders}/${encodeURIComponent(orderId)}/tracking`,
    );
  }
}

/** Whether a string is one of the eight statuses the server will accept. */
export function isOrderStatus(value: string | null | undefined): value is OrderStatus {
  return value !== null && value !== undefined && (ORDER_STATUSES as readonly string[]).includes(value);
}
