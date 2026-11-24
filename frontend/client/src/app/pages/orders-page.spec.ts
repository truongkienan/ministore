import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { RouterTestingHarness } from '@angular/router/testing';
import { Router } from '@angular/router';
import { appConfig } from '../app.config';
import { CART, CHECKOUT } from '../core/api.config';
import { SessionStore } from '../core/session.store';
import { OrderSummary } from '../core/order.types';
import { PageResponse } from '../core/shop.types';

/** A summary row, copied from the live probe. */
function row(overrides: Partial<OrderSummary> = {}): OrderSummary {
  return {
    id: '7b6d1a2c-5f3e-4a1b-9c8d-0e1f2a3b4c5d',
    orderNumber: 'MS-20261123-0001',
    status: 'PENDING',
    paymentMethod: 'COD',
    currency: 'VND',
    totalAmount: '125.5000',
    placedAt: '2026-11-23T08:13:33.821073300Z',
    ...overrides,
  };
}

function page(overrides: Partial<PageResponse<OrderSummary>> = {}): PageResponse<OrderSummary> {
  const content = overrides.content ?? [row()];
  return {
    content,
    page: 0,
    size: 20,
    totalElements: content.length,
    totalPages: content.length === 0 ? 0 : 1,
    first: true,
    last: true,
    ...overrides,
  };
}

function cart() {
  return {
    lines: [],
    unknownVariantIds: [],
    currency: 'VND',
    lineCount: 0,
    totalQuantity: 0,
    total: '0.0000',
    availabilityKnown: true,
  };
}

/**
 * Order history — TASK-130.
 *
 * `/orders` IS INSIDE TASK-123's GUARDED GROUP, so every test signs in before
 * navigating: an anonymous harness is redirected to /login and would never
 * render this page at all.
 */
describe('OrdersPage', () => {
  let http: HttpTestingController;
  let app: ApplicationRef;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    app = TestBed.inject(ApplicationRef);
    TestBed.inject(SessionStore).setAccessToken('a-live-token', 900);
  });

  afterEach(() => localStorage.clear());

  /**
   * Drain, tick, flush — interleaved in a loop, which is the only ordering that
   * works with a navigation in flight (v11.33). httpResource schedules its
   * fetch through an effect, so nothing is requested until a tick; and
   * whenStable() deadlocks before a flush, because an unanswered request is
   * itself a pending task.
   */
  async function open(url = '/orders', body: PageResponse<OrderSummary> | 'error' = page()) {
    const harness = await RouterTestingHarness.create(url);

    const seen: string[] = [];
    for (let pass = 0; pass < 4; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
      /* The session restore's cart load fires too; answer it and move on. */
      for (const request of http.match((r) => r.url === CART.get && r.method === 'GET')) {
        request.flush(cart());
      }
      for (const request of http.match((r) => r.url === CHECKOUT.orders)) {
        seen.push(request.request.urlWithParams);
        if (body === 'error') {
          request.flush(
            { status: 500, code: 'INTERNAL', message: 'Orders are unavailable.' },
            { status: 500, statusText: 'Server Error' },
          );
        } else {
          request.flush(body);
        }
      }
    }
    harness.detectChanges();

    return { harness, seen, dom: () => harness.routeNativeElement as HTMLElement };
  }

  async function settle(harness: { detectChanges: () => void }) {
    for (let pass = 0; pass < 3; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
    }
    harness.detectChanges();
  }

  function filterLink(dom: HTMLElement, text: string): HTMLAnchorElement {
    return Array.from(dom.querySelectorAll<HTMLAnchorElement>('.product-category a')).find(
      (a) => a.textContent?.trim() === text,
    )!;
  }

  describe('what it asks for', () => {
    it('requests page 0 at size 20 with no status when the URL carries none', async () => {
      const { seen } = await open('/orders');

      expect(seen.length).toBe(1);
      expect(seen[0]).toContain('page=0');
      expect(seen[0]).toContain('size=20');
      expect(seen[0]).not.toContain('status');
    });

    it('forwards a status the server accepts', async () => {
      const { seen } = await open('/orders?status=SHIPPED');

      expect(seen[0]).toContain('status=SHIPPED');
    });

    it('DROPS an unknown status from the URL — the 400 names neither parameter nor values', async () => {
      const { seen, dom } = await open('/orders?status=NONSENSE');

      expect(seen[0]).not.toContain('NONSENSE');
      expect(seen[0]).not.toContain('status');
      /* And the strip shows "All" as active rather than a status nobody chose. */
      expect(filterLink(dom(), 'All').classList).toContain('active');
    });

    it('reads the page out of the URL', async () => {
      const { seen } = await open('/orders?page=2', page({ page: 2, first: false }));

      expect(seen[0]).toContain('page=2');
    });

    it('treats a nonsense page as the first one rather than passing it on', async () => {
      const { seen } = await open('/orders?page=banana');

      expect(seen[0]).toContain('page=0');
      expect(seen[0]).not.toContain('banana');
    });
  });

  describe('the rows', () => {
    it('shows the order NUMBER, which is what a customer quotes', async () => {
      const { dom } = await open();

      expect(dom().textContent).toContain('MS-20261123-0001');
    });

    it('links a row to the order detail route by id, not by number', async () => {
      const { dom } = await open();

      const links = Array.from(dom().querySelectorAll<HTMLAnchorElement>('tbody a'));
      expect(links.length).toBeGreaterThan(0);
      for (const link of links) {
        expect(link.getAttribute('href')).toBe('/orders/7b6d1a2c-5f3e-4a1b-9c8d-0e1f2a3b4c5d');
      }
    });

    it('renders VND with no minor unit — not "₫125.50"', async () => {
      const { dom } = await open();

      const total = dom().querySelector('tbody .total')!.textContent!;
      expect(total).not.toContain('125.50');
      expect(total.replace(/\s/g, '')).toContain('126');
    });

    it('spells out COD rather than showing the code', async () => {
      const { dom } = await open();

      expect(dom().textContent).toContain('Cash on delivery');
    });

    it('counts ORDERS, because a summary row carries no item count at all', async () => {
      const { dom } = await open(
        '/orders',
        page({ content: [row(), row({ id: 'b', orderNumber: 'MS-20261123-0002' })] }),
      );

      expect(dom().textContent).toContain('2 orders');
    });

    it('says "1 order" for one', async () => {
      const { dom } = await open();

      expect(dom().textContent).toContain('1 order');
      expect(dom().textContent).not.toContain('1 orders');
    });
  });

  describe('the empty and error states', () => {
    it('offers the shop when there are no orders at all', async () => {
      const { dom } = await open('/orders', page({ content: [], totalElements: 0 }));

      expect(dom().textContent).toContain('No orders to show');
      expect(dom().querySelector<HTMLAnchorElement>('a[href="/shop"]')).not.toBeNull();
    });

    it('offers to clear the filter when a status matched nothing — a 200, not a 404', async () => {
      const { dom } = await open(
        '/orders?status=DELIVERED',
        page({ content: [], totalElements: 0 }),
      );

      expect(dom().textContent).toContain('Nothing is DELIVERED');
      expect(dom().textContent).toContain('Show all orders');
      /* Not the shop button: this shopper has orders, just none in this status. */
      expect(dom().querySelector('a[href="/shop"]')).toBeNull();
    });

    it('shows the server message on a failure and no table', async () => {
      const { dom } = await open('/orders', 'error');

      expect(dom().querySelector('.alert-danger')!.textContent).toContain(
        'Orders are unavailable.',
      );
      expect(dom().querySelector('tbody')).toBeNull();
    });

    it('does not throw reading an errored resource — value() would (v11.34)', async () => {
      const { harness, dom } = await open('/orders', 'error');

      expect(() => harness.detectChanges()).not.toThrow();
      expect(dom().textContent).not.toContain('No orders to show');
    });

    it('THE COMPUTEDS THEMSELVES SURVIVE AN ERROR, not just the branch order', async () => {
      const { harness } = await open('/orders', 'error');

      /*
       * READ THROUGH THE INSTANCE, because the template never consults these
       * while the error branch is rendering — and that is the whole point.
       * Break probes removed the hasValue() guards from `rows` and `pager` and
       * NOTHING FAILED: the error branch is tested first, so an unguarded
       * `value()` was never reached. That is the third and fourth instance of
       * the shape v11.33 and v11.35 recorded (the shop's `isEmpty`, the cart's
       * `hasStockWarning`), and v11.34's latent product-page crash survived in
       * exactly this way — correct only because of where a branch sits.
       *
       * The branch order is asserted by the two tests above. This asserts the
       * guards underneath it, so moving a branch can no longer uncover a throw.
       */
      const page = harness.routeDebugElement!.componentInstance as {
        rows: () => readonly unknown[];
        total: () => number;
        isEmpty: () => boolean;
        pager: () => { page: number; totalPages: number; first: boolean; last: boolean };
      };

      expect(() => page.rows()).not.toThrow();
      expect(page.rows()).toEqual([]);
      expect(() => page.total()).not.toThrow();
      expect(page.total()).toBe(0);
      expect(page.isEmpty()).toBe(true);
      expect(() => page.pager()).not.toThrow();
      expect(page.pager()).toEqual({ page: 0, totalPages: 0, first: true, last: true });
    });
  });

  describe('filtering', () => {
    it('puts the chosen status in the URL rather than filtering in memory', async () => {
      const { harness, dom } = await open();

      filterLink(dom(), 'SHIPPED').click();
      await settle(harness);

      expect(TestBed.inject(Router).url).toContain('status=SHIPPED');
    });

    it('RESETS THE PAGE when the filter changes — page 4 of a shorter list is blank', async () => {
      const { harness, dom } = await open('/orders?page=3', page({ page: 3, first: false }));

      filterLink(dom(), 'CANCELLED').click();
      await settle(harness);

      const url = TestBed.inject(Router).url;
      expect(url).toContain('status=CANCELLED');
      expect(url).not.toContain('page=');
    });

    it('OMITS the parameter for "All" rather than sending it blank', async () => {
      const { harness, dom } = await open('/orders?status=SHIPPED');

      filterLink(dom(), 'All').click();
      await settle(harness);

      expect(TestBed.inject(Router).url).not.toContain('status');
    });

    it('marks the active status, and only it', async () => {
      const { dom } = await open('/orders?status=PAID');

      const active = Array.from(
        dom().querySelectorAll<HTMLAnchorElement>('.product-category a.active'),
      ).map((a) => a.textContent?.trim());
      expect(active).toEqual(['PAID']);
    });

    it('offers all eight statuses plus All', async () => {
      const { dom } = await open();

      expect(dom().querySelectorAll('.product-category a').length).toBe(9);
    });

    it('re-requests when the filter changes rather than reusing the first answer', async () => {
      const { harness, dom } = await open();

      filterLink(dom(), 'SHIPPED').click();
      await settle(harness);

      const again = http.match((r) => r.url === CHECKOUT.orders);
      expect(again.length).toBe(1);
      expect(again[0].request.params.get('status')).toBe('SHIPPED');
      again[0].flush(page({ content: [] }));
    });
  });

  it('pages through the list by URL', async () => {
    const { harness, dom } = await open(
      '/orders',
      page({ page: 0, totalPages: 3, first: true, last: false }),
    );

    const next = Array.from(dom().querySelectorAll<HTMLAnchorElement>('.block-27 a')).find((a) =>
      a.textContent?.trim().includes('2'),
    )!;
    next.click();
    await settle(harness);

    expect(TestBed.inject(Router).url).toContain('page=1');
    for (const request of http.match((r) => r.url === CHECKOUT.orders)) {
      request.flush(page({ page: 1 }));
    }
  });
});
