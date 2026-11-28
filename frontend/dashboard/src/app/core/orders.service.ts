import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from './api.config';
import { Page } from './inventory.service';

/** The eight values ck_orders_status allows. */
export type OrderStatus =
  | 'PENDING'
  | 'PAID'
  | 'CONFIRMED'
  | 'PROCESSING'
  | 'SHIPPED'
  | 'DELIVERED'
  | 'CANCELLED'
  | 'REFUNDED';

export type PaymentMethod = 'COD' | 'PAYPAL';

export interface OrderSummary {
  readonly id: string;
  readonly orderNumber: string;
  readonly customerId: string;
  readonly customerEmail: string;
  readonly customerName: string;
  readonly status: OrderStatus;
  readonly paymentMethod: PaymentMethod;
  readonly currency: string;
  readonly totalAmount: string;
  readonly placedAt: string;
}

export interface OrderLine {
  readonly variantId: string;
  readonly sku: string;
  readonly productName: string;
  readonly variantName: string | null;
  readonly unitCode: string;
  readonly unitPrice: string;
  readonly quantity: number;
  readonly lineTotal: string;
}

export interface ShippingAddress {
  readonly recipientName: string;
  readonly phone: string;
  readonly line1: string;
  readonly wardName: string;
  readonly provinceName: string;
  readonly countryName: string;
}

export interface StatusHistoryEntry {
  readonly id: string;
  readonly fromStatus: OrderStatus | null;
  readonly toStatus: OrderStatus;

  /** CUSTOMER-FACING — published on the customer's tracking timeline. */
  readonly reason: string | null;

  /** Staff only. The only place this is readable at all. */
  readonly internalNote: string | null;

  readonly changedBy: string | null;
  readonly occurredAt: string;
}

export interface OrderDetail {
  readonly id: string;
  readonly orderNumber: string;
  readonly status: OrderStatus;
  readonly paymentMethod: PaymentMethod;
  readonly customerId: string;
  readonly customerEmail: string;
  readonly customerName: string;
  readonly currency: string;
  readonly subtotalAmount: string;
  readonly shippingAmount: string;
  readonly discountAmount: string;
  readonly totalAmount: string;
  readonly lines: readonly OrderLine[];
  readonly shippingAddress: ShippingAddress;
  readonly timeline: readonly StatusHistoryEntry[];

  /**
   * THE STATUSES THIS ORDER MAY MOVE TO, computed server-side from
   * OrderTransition — added by TASK-144's first half.
   *
   * THE DASHBOARD KEEPS NO COPY OF THE STATE MACHINE, deliberately.
   * OrderTransition calls itself "the single source of truth for the order
   * lifecycle" and warns against spreading it; a TypeScript copy would be one
   * layer further away with no test able to compare the two. The page renders
   * exactly these and nothing else.
   *
   * The edges are not guessable: DELIVERED still allows PAID, because Cash on
   * Delivery settles after the goods arrive, and SHIPPED allows only DELIVERED,
   * because a parcel in transit cannot be un-sent. Empty means terminal.
   */
  readonly allowedTransitions: readonly OrderStatus[];

  readonly placedAt: string;
  readonly updatedAt: string;
}

/** One day of the home page's order history — TASK-204. */
export interface DailyOrderCount {
  /** An ISO calendar date, `yyyy-MM-dd`, cut in the zone that was requested. */
  readonly date: string;
  readonly count: number;
}

/**
 * `GET /api/v1/internal/orders/summary` — TASK-204.
 *
 * `countsByStatus` CARRIES ALL EIGHT STATUSES, zero-filled server-side, and
 * `ordersPerDay` carries every day of the window including the quiet ones. Both
 * guarantees are the server's; a chart that had to fill gaps itself would need a
 * second copy of the status list and the calendar.
 *
 * THERE IS NO REVENUE FIGURE, deliberately. Currency is per-variant in this
 * system and an order inherits its cart's, so the orders table holds amounts in
 * whatever has been sold — summing them would give a number in no currency at
 * all. The template's bar chart was revenue by month; this one is counts.
 */
export interface OrderStats {
  readonly countsByStatus: Readonly<Record<OrderStatus, number>>;
  readonly ordersPerDay: readonly DailyOrderCount[];

  /** Lifetime, every status. NOT the window's total — that is the series' sum. */
  readonly totalOrders: number;

  /** Echoed back, because the server clamps `days` to 1..90. */
  readonly windowDays: number;

  /** Echoed back, so a caller can see it was given UTC by default. */
  readonly zone: string;
}

export interface OrderSearch {
  readonly status?: OrderStatus | '';
  readonly customerEmail?: string;
  readonly orderNumber?: string;
  readonly placedFrom?: string;
  readonly placedTo?: string;
  readonly page?: number;
  readonly size?: number;
}

export interface StatusChange {
  readonly status: OrderStatus;

  /** Customer-facing; appears on their tracking timeline verbatim. */
  readonly reason?: string;

  /** Staff only; never shown to the customer. */
  readonly internalNote?: string;
}

const ORDERS = `${API_BASE_URL}/api/v1/internal/orders`;

/**
 * Order search, detail and status advancement — TASK-144.
 *
 * THE SEARCH IS SERVER-SIDE, unlike the stock and user listings. This endpoint
 * takes status, customerEmail, orderNumber, placedFrom, placedTo, page and
 * size, so `DataTable`'s client-side filter would be filtering one page of
 * results and silently missing the rest — which is the right behaviour for tens
 * of staff accounts and the wrong one for an order history.
 *
 * `order:read` IS NOT A PERMISSION TO HAND OUT BROADLY, and the detail
 * response's own comment says why: it carries the customer's name, email, phone
 * and delivery address, because "a support agent who cannot see the delivery
 * address cannot answer 'where is my parcel'". Worth knowing when deciding who
 * gets the Orders page.
 */
@Injectable({ providedIn: 'root' })
export class OrdersService {
  private readonly http = inject(HttpClient);

  search(criteria: OrderSearch = {}): Observable<Page<OrderSummary>> {
    /*
     * HttpParams RATHER THAN A HAND-BUILT QUERY STRING, unlike
     * inventory.service's two fixed-parameter calls.
     *
     * Seven optional criteria is where hand-assembly starts going wrong: it
     * has to encode each value itself — an email's `@` and a `+` in a date
     * both need escaping — and the result is opaque to anything inspecting the
     * request, so a test can only match the whole URL as a string rather than
     * ask what was actually sent.
     */
    let params = new HttpParams().set('page', criteria.page ?? 0).set('size', criteria.size ?? 20);

    // Only non-empty values are sent: each is optional server-side, and an
    // empty `status=` would fail enum conversion with a 400.
    if (criteria.status) {
      params = params.set('status', criteria.status);
    }
    if (criteria.customerEmail) {
      params = params.set('customerEmail', criteria.customerEmail);
    }
    if (criteria.orderNumber) {
      params = params.set('orderNumber', criteria.orderNumber);
    }
    if (criteria.placedFrom) {
      // The endpoint takes an Instant, so a date input's yyyy-MM-dd needs the
      // time and zone appended or Spring cannot convert it.
      params = params.set('placedFrom', `${criteria.placedFrom}T00:00:00Z`);
    }
    if (criteria.placedTo) {
      // End of the chosen day rather than its start, so "to 19 November"
      // includes the 19th — which is what a person means by it.
      params = params.set('placedTo', `${criteria.placedTo}T23:59:59Z`);
    }

    return this.http.get<Page<OrderSummary>>(ORDERS, { params });
  }

  detail(orderId: string): Observable<OrderDetail> {
    return this.http.get<OrderDetail>(`${ORDERS}/${orderId}`);
  }

  /**
   * The home page's order figures — TASK-204.
   *
   * ONE REQUEST FOR BOTH CHARTS. v11.55 decided the stat cards should compose
   * existing list endpoints with `size=1` rather than add summary endpoints, and
   * recorded "a grouped series" as its own reversal trigger. Both charts are
   * grouped series, so this endpoint exists; the stock and product counts still
   * compose, because a single filtered figure is not what that trigger
   * describes.
   *
   * THE ZONE IS THE BROWSER'S, AND SENDING IT IS THE WHOLE POINT. The server
   * defaults to UTC, which is seven hours behind the store — so every order
   * placed in Vietnam before 07:00 would land in UTC's yesterday and a morning
   * shift would open this page to a figure of zero. Nothing in the backend
   * configures a zone, so the viewer's is the only one that means "today".
   *
   * `resolvedOptions().timeZone` is an IANA id in every browser that supports
   * Intl, which is all of them; the server validates it and answers 400
   * UNKNOWN_TIME_ZONE for anything it does not recognise, so a stale id degrades
   * to a visible error rather than a wrong chart.
   */
  stats(days = 7): Observable<OrderStats> {
    const params = new HttpParams()
      .set('days', days)
      .set('zone', Intl.DateTimeFormat().resolvedOptions().timeZone);

    return this.http.get<OrderStats>(`${ORDERS}/summary`, { params });
  }

  /**
   * Advances an order.
   *
   * PATCH, not PUT: it changes one field and the server fills the rest of the
   * history row itself.
   *
   * TWO TEXT FIELDS AND THE FORM MUST KEEP THEM APART.
   * OrderStatusChangeRequest's own comment is explicit about why: "which one a
   * staff member types into decides who reads it... a single 'notes' box is how
   * a note about a customer ends up on that customer's tracking page." reason
   * is published verbatim to the customer; internalNote is never shown to them.
   */
  changeStatus(orderId: string, change: StatusChange): Observable<OrderDetail> {
    return this.http.patch<OrderDetail>(`${ORDERS}/${orderId}/status`, change);
  }
}
