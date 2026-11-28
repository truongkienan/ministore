import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_BASE_URL } from '../core/api.config';
import { ProductSummary } from '../core/catalog.service';
import { Page } from '../core/inventory.service';
import { OrderStats, OrderStatus, OrderSummary } from '../core/orders.service';
import { PermissionService } from '../core/permission.service';
import { HomePage } from './home-page';

const ORDERS = `${API_BASE_URL}/api/v1/internal/orders`;
const STOCK = `${API_BASE_URL}/api/v1/admin/stock`;
const PRODUCTS = `${API_BASE_URL}/api/v1/admin/products`;

/** Every status at zero, as the server guarantees it sends them. */
function zeroCounts(): Record<OrderStatus, number> {
  return {
    PENDING: 0,
    CONFIRMED: 0,
    PAID: 0,
    PROCESSING: 0,
    SHIPPED: 0,
    DELIVERED: 0,
    CANCELLED: 0,
    REFUNDED: 0,
  };
}

function stats(overrides: Partial<OrderStats> = {}): OrderStats {
  return {
    countsByStatus: zeroCounts(),
    ordersPerDay: [
      { date: '2026-11-22', count: 0 },
      { date: '2026-11-23', count: 0 },
      { date: '2026-11-24', count: 0 },
      { date: '2026-11-25', count: 0 },
      { date: '2026-11-26', count: 0 },
      { date: '2026-11-27', count: 0 },
      { date: '2026-11-28', count: 0 },
    ],
    totalOrders: 0,
    windowDays: 7,
    zone: 'Asia/Ho_Chi_Minh',
    ...overrides,
  };
}

function order(overrides: Partial<OrderSummary> = {}): OrderSummary {
  return {
    id: '33333333-3333-3333-3333-333333333333',
    orderNumber: 'MS-20261128-0001',
    customerId: '44444444-4444-4444-4444-444444444444',
    customerEmail: 'alice@example.invalid',
    customerName: 'Alice Probe',
    status: 'PENDING',
    paymentMethod: 'COD',
    currency: 'VND',
    totalAmount: '125.5000',
    placedAt: '2026-11-28T09:15:00Z',
    ...overrides,
  };
}

function product(overrides: Partial<ProductSummary> = {}): ProductSummary {
  return {
    id: '55555555-5555-5555-5555-555555555555',
    name: 'Live Probe Spinach',
    slug: 'live-probe-spinach',
    unitCode: 'kg',
    status: 'ACTIVE',
    ...overrides,
  };
}

function page<T>(content: T[], totalElements = content.length): Page<T> {
  return { content, page: 0, size: 10, totalElements, totalPages: 1, first: true, last: true };
}

/**
 * The dashboard home page — TASK-204.
 *
 * THE TESTS THAT MATTER, and each is a way this page could be wrong while
 * looking right:
 *
 *  - "orders today" is the LAST point of the series, not the first. A series
 *    runs oldest first and an off-by-one at either end reports a quiet Tuesday
 *    as today's trade.
 *  - A failed request shows an em dash, NOT a zero. "0 items below reorder
 *    level" is exactly what an operator hopes to see and exactly the wrong
 *    thing to show when the query never ran.
 *  - A hidden card does NOT fire its request. `*appHasPermission` removes the
 *    markup; the request is gated separately, and without that gate every
 *    ORDER_MANAGER gets two 403s per page load.
 *  - The zone goes OUT with the request. The server defaults to UTC, seven
 *    hours behind the store, so omitting it makes every morning's orders
 *    yesterday's.
 *  - The geometry is asserted on the RENDERED SVG attributes, not on the
 *    computed signals — v11.34's lesson about `[value]` on a select applies to
 *    any attribute binding.
 */
describe('HomePage', () => {
  let fixture: ComponentFixture<HomePage>;
  let dom: HTMLElement;
  let http: HttpTestingController;

  interface Options {
    readonly permissions?: string[];
    readonly stats?: OrderStats;
    readonly recent?: OrderSummary[];
    readonly lowStock?: number;
    readonly products?: ProductSummary[];

    /** Fail the stats request instead of answering it. */
    readonly statsFails?: boolean;

    /** Fail the two composed figure requests instead of answering them. */
    readonly sideFigureFails?: boolean;
  }

  async function render(options: Options = {}) {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });

    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(
      options.permissions ?? ['order:read', 'product:read', 'inventory:read'],
    );

    fixture = TestBed.createComponent(HomePage);
    fixture.detectChanges();

    const summary = http.expectOne((request) => request.url === `${ORDERS}/summary`);
    if (options.statsFails) {
      summary.flush('', { status: 500, statusText: 'Server Error' });
    } else {
      summary.flush(options.stats ?? stats());
    }

    http
      .expectOne((request) => request.url === ORDERS)
      .flush(page(options.recent ?? [order()]));

    for (const pending of http.match((request) => request.url.startsWith(STOCK))) {
      if (options.sideFigureFails) {
        pending.flush('', { status: 500, statusText: 'Server Error' });
      } else {
        pending.flush(page([], options.lowStock ?? 0));
      }
    }

    for (const pending of http.match((request) => request.url === PRODUCTS)) {
      if (options.sideFigureFails) {
        pending.flush('', { status: 500, statusText: 'Server Error' });
      } else {
        pending.flush(options.products ?? [product()]);
      }
    }

    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
    return summary;
  }

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  function cardValue(label: string): string | undefined {
    const card = Array.from(dom.querySelectorAll<HTMLElement>('.card')).find((candidate) =>
      candidate.textContent?.includes(label),
    );
    return card?.querySelector('.h4')?.textContent?.trim();
  }

  // ===================================================================
  //  The four figures
  // ===================================================================

  describe('the figure cards', () => {
    /**
     * TODAY IS THE LAST POINT. The series runs oldest first, so reading [0]
     * would report a week ago — a plausible-looking number that is simply a
     * different day, and nothing would ever raise it.
     */
    it('reads orders today from the END of the series', async () => {
      await render({
        stats: stats({
          ordersPerDay: [
            { date: '2026-11-27', count: 4 },
            { date: '2026-11-28', count: 11 },
          ],
        }),
      });

      expect(cardValue('Orders today')).toBe('11');
    });

    it('reads awaiting payment from the PENDING status count', async () => {
      await render({ stats: stats({ countsByStatus: { ...zeroCounts(), PENDING: 6 } }) });

      expect(cardValue('Awaiting payment')).toBe('6');
    });

    /**
     * ONE REQUEST, TWO FIGURES. The whole point of v11.55's composition
     * decision is that these two cards cost nothing beyond the charts' own
     * fetch; a separate `?status=PENDING&size=1` call would also work and would
     * be the version that drifts from the chart beside it.
     */
    it('takes both order figures from the single summary request', async () => {
      await render({
        stats: stats({
          countsByStatus: { ...zeroCounts(), PENDING: 6 },
          ordersPerDay: [{ date: '2026-11-28', count: 11 }],
        }),
      });

      // http.verify() in afterEach is the real assertion here: any extra
      // order-service request would fail it.
      expect(cardValue('Orders today')).toBe('11');
      expect(cardValue('Awaiting payment')).toBe('6');
    });

    /** size=1 — the figure is totalElements, so the row itself is waste. */
    it('asks the stock endpoint only for a count', async () => {
      TestBed.configureTestingModule({
        providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
      });
      http = TestBed.inject(HttpTestingController);
      TestBed.inject(PermissionService).grant(['order:read', 'inventory:read']);

      fixture = TestBed.createComponent(HomePage);
      fixture.detectChanges();

      const stock = http.expectOne((request) => request.url.startsWith(STOCK));
      expect(stock.request.urlWithParams).toContain('belowReorder=true');
      expect(stock.request.urlWithParams).toContain('size=1');

      stock.flush(page([], 3));
      http.expectOne((request) => request.url === `${ORDERS}/summary`).flush(stats());
      http.expectOne((request) => request.url === ORDERS).flush(page([]));
      fixture.detectChanges();

      expect((fixture.nativeElement as HTMLElement).textContent).toContain('3');
    });

    /**
     * ACTIVE PRODUCTS, NOT ALL OF THEM. The admin listing deliberately includes
     * ARCHIVED rows so they can be restored (v11.21) and DRAFT rows are
     * invisible to the shop, so a raw length would report catalogue the
     * storefront cannot sell.
     */
    it('counts only ACTIVE products', async () => {
      await render({
        products: [
          product({ id: 'a', status: 'ACTIVE' }),
          product({ id: 'b', status: 'ACTIVE' }),
          product({ id: 'c', status: 'DRAFT' }),
          product({ id: 'd', status: 'ARCHIVED' }),
        ],
      });

      expect(cardValue('Active products')).toBe('2');
    });

    /**
     * A FAILED FIGURE IS AN EM DASH, NOT A ZERO — the most consequential
     * assertion in this file. "0 below reorder level" is good news; showing it
     * when the request failed is a dashboard that lies in the reassuring
     * direction.
     */
    it('shows an em dash rather than zero when a figure cannot be loaded', async () => {
      await render({ sideFigureFails: true });

      expect(cardValue('Below reorder level')).toBe('—');
      expect(cardValue('Active products')).toBe('—');
    });

    /** And a genuine zero is shown as zero, or the dash would mean nothing. */
    it('shows a real zero as zero', async () => {
      await render({ lowStock: 0, products: [product({ status: 'DRAFT' })] });

      expect(cardValue('Below reorder level')).toBe('0');
      expect(cardValue('Active products')).toBe('0');
    });

    /**
     * The pending card's link carries the filter, and the Orders page reads it.
     * A link that landed on the unfiltered listing would show a different set
     * of rows from the number just clicked.
     */
    it('links the pending card to the orders page filtered by PENDING', async () => {
      await render();

      const link = Array.from(dom.querySelectorAll<HTMLAnchorElement>('a')).find((candidate) =>
        candidate.textContent?.includes('View pending'),
      );

      expect(link?.getAttribute('href')).toBe('/orders?status=PENDING');
    });
  });

  // ===================================================================
  //  Permission gating — markup AND requests
  // ===================================================================

  describe('permission gating', () => {
    it('hides the product and stock cards without their permissions', async () => {
      await render({ permissions: ['order:read'] });

      expect(dom.textContent).not.toContain('Active products');
      expect(dom.textContent).not.toContain('Below reorder level');
    });

    /**
     * THE REQUESTS MUST BE GATED TOO, not only the markup. `*appHasPermission`
     * removes the card; if the fetch still fired, every ORDER_MANAGER — who
     * holds neither permission — would collect two 403s on every page load.
     * http.verify() in afterEach is what proves it: an unexpected outstanding
     * request fails the test.
     */
    it('does not even request the figures it may not show', async () => {
      await render({ permissions: ['order:read'] });

      expect(http.match((request) => request.url.startsWith(STOCK)).length).toBe(0);
      expect(http.match((request) => request.url === PRODUCTS).length).toBe(0);
    });
  });

  // ===================================================================
  //  The request itself
  // ===================================================================

  describe('the summary request', () => {
    /**
     * THE ZONE IS SENT, AND IT IS THE BROWSER'S. The server defaults to UTC,
     * seven hours behind the store, so omitting this would put every order
     * placed before 07:00 in Vietnam into yesterday's bucket — and a morning
     * shift would see "Orders today: 0" after a busy hour.
     *
     * Asserted against Intl's own answer rather than a hard-coded zone, because
     * CI does not run in Hanoi and pinning one would assert the test
     * environment rather than the behaviour.
     */
    it('sends the browser time zone with the request', async () => {
      const summary = await render();

      expect(summary.request.params.get('zone')).toBe(
        Intl.DateTimeFormat().resolvedOptions().timeZone,
      );
    });

    it('asks for a seven-day window by default', async () => {
      const summary = await render();

      expect(summary.request.params.get('days')).toBe('7');
    });

    it('reports a failure rather than rendering empty charts silently', async () => {
      await render({ statsFails: true });

      expect(dom.textContent).toContain('could not be loaded');
    });
  });

  // ===================================================================
  //  The charts — asserted on the RENDERED SVG
  // ===================================================================

  describe('the orders-per-day chart', () => {
    function polyline(): SVGPolylineElement | null {
      return dom.querySelector<SVGPolylineElement>('[data-testid="orders-per-day"] polyline');
    }

    /**
     * ASSERTED ON THE RENDERED ATTRIBUTE, not on the computed signal. v11.34
     * records three occurrences of an attribute binding that the component held
     * correctly and the DOM did not; the computed being right is not the claim.
     */
    it('draws one vertex per day, in order', async () => {
      await render({
        stats: stats({
          ordersPerDay: [
            { date: '2026-11-26', count: 0 },
            { date: '2026-11-27', count: 5 },
            { date: '2026-11-28', count: 10 },
          ],
        }),
      });

      const points = polyline()!.getAttribute('points')!.trim().split(/\s+/);
      expect(points.length).toBe(3);

      const ys = points.map((point) => Number(point.split(',')[1]));

      // Zero sits on the baseline, the maximum at the top of the plot, and 5 of
      // 10 halfway between. SVG's y axis grows downwards, so higher counts have
      // SMALLER y — getting that backwards draws the chart upside down, which
      // is the one error that still looks like a chart.
      expect(ys[0]).toBeGreaterThan(ys[1]);
      expect(ys[1]).toBeGreaterThan(ys[2]);
      expect(ys[1] - ys[2]).toBeCloseTo(ys[0] - ys[1], 1);
    });

    /**
     * A WEEK OF ZEROES MUST STILL DRAW. max is 0 for an all-quiet series and
     * dividing by it gives NaN, which SVG renders as nothing at all — a blank
     * card with no error anywhere. The floor of 1 puts a flat line on the
     * baseline, which is the truthful picture.
     */
    it('draws a flat line rather than NaN when nothing was ordered', async () => {
      await render();

      const points = polyline()!.getAttribute('points')!;
      expect(points).not.toContain('NaN');

      const ys = points.trim().split(/\s+/).map((point) => Number(point.split(',')[1]));
      expect(new Set(ys).size).toBe(1);
      expect(ys.every((y) => Number.isFinite(y))).toBe(true);
    });

    /** A single-day window has no step to divide by; n-1 would be zero. */
    it('centres a single-point series instead of dividing by zero', async () => {
      await render({
        stats: stats({ windowDays: 1, ordersPerDay: [{ date: '2026-11-28', count: 2 }] }),
      });

      const points = polyline()!.getAttribute('points')!.trim().split(/\s+/);
      expect(points.length).toBe(1);
      expect(Number(points[0].split(',')[0])).toBeGreaterThan(0);
    });

    /** The fill closes to the baseline, which is what makes it an area chart. */
    it('closes the fill down to the baseline at both ends', async () => {
      await render({
        stats: stats({
          ordersPerDay: [
            { date: '2026-11-27', count: 3 },
            { date: '2026-11-28', count: 7 },
          ],
        }),
      });

      const fill = dom
        .querySelector<SVGPolygonElement>('[data-testid="orders-per-day"] polygon')!
        .getAttribute('points')!
        .trim()
        .split(/\s+/);

      // Two data points plus two baseline vertices.
      expect(fill.length).toBe(4);
      expect(fill[0].split(',')[1]).toBe(fill[3].split(',')[1]);
    });

    /**
     * THE DATE LABELS ARE SLICED, NOT PARSED. `new Date('2026-11-28')` is read
     * as UTC midnight and rendered locally, so west of Greenwich it prints the
     * 27th — reintroducing the off-by-one-day the zone parameter exists to
     * prevent, at the very last step.
     */
    it('labels the axis from the date string without re-interpreting it', async () => {
      await render({
        stats: stats({ ordersPerDay: [{ date: '2026-01-05', count: 1 }] }),
      });

      expect(dom.querySelector('[data-testid="orders-per-day"]')!.textContent).toContain('5 Jan');
    });
  });

  describe('the orders-by-status chart', () => {
    function bars(): SVGRectElement[] {
      return Array.from(
        dom.querySelectorAll<SVGRectElement>('[data-testid="orders-by-status"] rect[data-status]'),
      );
    }

    /**
     * EIGHT BARS ALWAYS, including the statuses with nothing in them. The
     * server zero-fills for exactly this reason: bars that appear and disappear
     * as trade moves between states reorder the chart between page loads.
     */
    it('draws a bar for every status, including the empty ones', async () => {
      await render({ stats: stats({ countsByStatus: { ...zeroCounts(), PAID: 4 } }) });

      expect(bars().length).toBe(8);
    });

    /**
     * THE SERVER'S KEY ORDER IS KEPT. The backend builds an EnumMap so the keys
     * arrive in lifecycle order; a local sort by count would reorder the rows
     * whenever trade moved.
     */
    it('keeps the order the server sent rather than sorting by count', async () => {
      await render({
        stats: stats({ countsByStatus: { ...zeroCounts(), PENDING: 1, DELIVERED: 99 } }),
      });

      expect(bars().map((bar) => bar.getAttribute('data-status'))).toEqual([
        'PENDING',
        'CONFIRMED',
        'PAID',
        'PROCESSING',
        'SHIPPED',
        'DELIVERED',
        'CANCELLED',
        'REFUNDED',
      ]);
    });

    /** Widths are proportional to the largest count, and zero is zero-width. */
    it('scales bar widths against the largest count', async () => {
      await render({
        stats: stats({ countsByStatus: { ...zeroCounts(), PENDING: 5, PAID: 10 } }),
      });

      const widthOf = (status: string) =>
        Number(bars().find((bar) => bar.getAttribute('data-status') === status)!.getAttribute('width'));

      expect(widthOf('PAID')).toBeGreaterThan(0);
      expect(widthOf('PENDING')).toBeCloseTo(widthOf('PAID') / 2, 1);
      expect(widthOf('SHIPPED')).toBe(0);
    });
  });

  // ===================================================================
  //  The recent-orders table
  // ===================================================================

  describe('recent orders', () => {
    it('asks for ten and renders them', async () => {
      TestBed.configureTestingModule({
        providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
      });
      http = TestBed.inject(HttpTestingController);
      TestBed.inject(PermissionService).grant(['order:read']);

      fixture = TestBed.createComponent(HomePage);
      fixture.detectChanges();

      const search = http.expectOne((request) => request.url === ORDERS);
      expect(search.request.params.get('size')).toBe('10');

      search.flush(page([order({ orderNumber: 'MS-20261128-0007' })]));
      http.expectOne((request) => request.url === `${ORDERS}/summary`).flush(stats());
      fixture.detectChanges();

      expect((fixture.nativeElement as HTMLElement).textContent).toContain('MS-20261128-0007');
    });

    /**
     * EACH ROW CARRIES ITS OWN CURRENCY. Currency is a per-variant attribute
     * here and an order inherits its cart's, so two rows of this table can
     * legitimately differ — a page-wide currency label would be wrong for one
     * of them.
     */
    it('shows each order in its own currency', async () => {
      await render({
        recent: [
          order({ id: 'a', orderNumber: 'MS-A', totalAmount: '125.5000', currency: 'VND' }),
          order({ id: 'b', orderNumber: 'MS-B', totalAmount: '9.99', currency: 'USD' }),
        ],
      });

      expect(dom.textContent).toContain('125.5000 VND');
      expect(dom.textContent).toContain('9.99 USD');
    });

    /**
     * THE TABLE'S FILTER IS OFF. Ten rows out of however many exist: a search
     * box here would look like the Orders page's and find nothing, which is the
     * trap v11.x recorded for client-side filtering of server-paged results.
     */
    it('offers no search box, because it holds one page of many', async () => {
      await render();

      expect(dom.querySelector('input[type="search"]')).toBeNull();
      expect(dom.textContent).toContain('View all orders');
    });
  });
});
