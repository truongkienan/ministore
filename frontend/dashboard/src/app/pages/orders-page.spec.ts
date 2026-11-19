import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_BASE_URL } from '../core/api.config';
import { Page } from '../core/inventory.service';
import { OrderDetail, OrderSummary } from '../core/orders.service';
import { PermissionService } from '../core/permission.service';
import { OrdersPage } from './orders-page';

const ORDERS = `${API_BASE_URL}/api/v1/internal/orders`;

function summary(overrides: Partial<OrderSummary> = {}): OrderSummary {
  return {
    id: 'o-1',
    orderNumber: 'MS-0001',
    customerId: 'c-1',
    customerEmail: 'alice@example.com',
    customerName: 'Alice',
    status: 'CONFIRMED',
    paymentMethod: 'COD',
    currency: 'VND',
    totalAmount: '251.0000',
    placedAt: '2026-11-18T09:00:00Z',
    ...overrides,
  };
}

function detail(overrides: Partial<OrderDetail> = {}): OrderDetail {
  return {
    id: 'o-1',
    orderNumber: 'MS-0001',
    status: 'CONFIRMED',
    paymentMethod: 'COD',
    customerId: 'c-1',
    customerEmail: 'alice@example.com',
    customerName: 'Alice',
    currency: 'VND',
    subtotalAmount: '251.0000',
    shippingAmount: '0.0000',
    discountAmount: '0.0000',
    totalAmount: '251.0000',
    lines: [
      {
        variantId: 'v-1',
        sku: 'CARROT-1KG',
        productName: 'Organic carrots',
        variantName: '1 kg',
        unitCode: 'kg',
        unitPrice: '125.5000',
        quantity: 2,
        lineTotal: '251.0000',
      },
    ],
    shippingAddress: {
      recipientName: 'Alice',
      phone: '0900000000',
      line1: '1 Example Street',
      wardName: 'Ward 1',
      provinceName: 'Hanoi',
      countryName: 'Vietnam',
    },
    timeline: [
      {
        id: 'h-1',
        fromStatus: null,
        toStatus: 'PENDING',
        reason: 'Order placed',
        internalNote: null,
        changedBy: null,
        occurredAt: '2026-11-18T09:00:00Z',
      },
    ],
    allowedTransitions: ['PROCESSING', 'CANCELLED'],
    placedAt: '2026-11-18T09:00:00Z',
    updatedAt: '2026-11-18T09:05:00Z',
    ...overrides,
  };
}

function page<T>(content: T[], totalPages = 1, totalElements = content.length): Page<T> {
  return { content, page: 0, size: 20, totalElements, totalPages, first: true, last: totalPages <= 1 };
}

/**
 * Order search, detail and status advancement — TASK-144.
 *
 * THE TESTS THAT MATTER ARE ABOUT WHERE THE STATE MACHINE LIVES. The expected
 * result is "disallowed transitions are not offered", and this page holds no
 * copy of the graph — it renders `allowedTransitions` from the server. So the
 * decisive tests feed a deliberately odd allowedTransitions and assert the
 * buttons follow it, which a page with its own graph would fail.
 */
describe('OrdersPage', () => {
  let fixture: ComponentFixture<OrdersPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;

  /**
   * The pending search request, matched by PATH rather than by URL string.
   *
   * expectOne(string) compares against `urlWithParams`, so a bare path never
   * matches a request carrying HttpParams — which is what the first version of
   * this spec got wrong. A predicate on `url` matches the path and leaves the
   * parameters available to assert, which is the whole reason the service uses
   * HttpParams rather than a hand-built query string.
   */
  function searchRequest() {
    return http.expectOne((candidate) => candidate.url === ORDERS);
  }

  async function render(options: { permissions?: string[]; rows?: OrderSummary[] } = {}) {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });

    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(options.permissions ?? ['order:read', 'order:update']);

    fixture = TestBed.createComponent(OrdersPage);
    fixture.detectChanges();

    searchRequest().flush(page(options.rows ?? [summary()]));
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  }

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  function buttonLabelled(label: string): HTMLButtonElement | undefined {
    return Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find(
      (candidate) =>
        candidate.closest('thead') === null && candidate.textContent?.trim().startsWith(label),
    );
  }

  function advancementButtons(): string[] {
    return Array.from(dom.querySelectorAll<HTMLButtonElement>('button'))
      .map((button) => button.textContent?.trim() ?? '')
      .filter((text) => text.startsWith('Mark '));
  }

  function setInput(selector: string, value: string): void {
    const input = dom.querySelector<HTMLInputElement>(selector)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  async function openDetail(over: Partial<OrderDetail> = {}) {
    buttonLabelled('Open')!.click();
    http.expectOne(`${ORDERS}/o-1`).flush(detail(over));
    fixture.detectChanges();
  }

  describe('search', () => {
    it('lists the orders the server returned', async () => {
      await render();

      expect(dom.textContent).toContain('MS-0001');
      expect(dom.textContent).toContain('alice@example.com');
      expect(dom.querySelector('.badge-primary')?.textContent?.trim()).toBe('CONFIRMED');
    });

    /**
     * SERVER-SIDE, which is this page's one structural difference from the
     * others. DataTable's own filter would search the single page it was
     * handed and silently miss the rest of an order history.
     */
    it('sends the filter criteria to the server', async () => {
      await render();

      setInput('#searchOrderNumber', 'MS-0042');
      setInput('#searchEmail', 'bob@example.com');
      const status = dom.querySelector<HTMLSelectElement>('#searchStatus')!;
      status.value = 'SHIPPED';
      status.dispatchEvent(new Event('change'));
      fixture.detectChanges();

      buttonLabelled('Search')!.click();

      const request = searchRequest();
      expect(request.request.params.get('orderNumber')).toBe('MS-0042');
      expect(request.request.params.get('customerEmail')).toBe('bob@example.com');
      expect(request.request.params.get('status')).toBe('SHIPPED');
      request.flush(page([]));
    });

    /** An empty status must not be sent: the enum conversion would 400. */
    it('omits empty criteria rather than sending blanks', async () => {
      await render();

      buttonLabelled('Search')!.click();

      const request = searchRequest();
      expect(request.request.params.has('status')).toBe(false);
      expect(request.request.params.has('customerEmail')).toBe(false);
      request.flush(page([]));
    });

    /**
     * A date input gives yyyy-MM-dd and the endpoint takes an Instant, so the
     * time and zone have to be appended — and the TO date must cover the whole
     * day, because "to 19 November" includes the 19th.
     */
    it('turns a date range into instants covering whole days', async () => {
      await render();

      setInput('#searchFrom', '2026-11-01');
      setInput('#searchTo', '2026-11-19');
      buttonLabelled('Search')!.click();

      const request = searchRequest();
      expect(request.request.params.get('placedFrom')).toBe('2026-11-01T00:00:00Z');
      expect(request.request.params.get('placedTo')).toBe('2026-11-19T23:59:59Z');
      request.flush(page([]));
    });

    it('pages through results', async () => {
      await render();
      // Re-flush with more than one page.
      buttonLabelled('Search')!.click();
      searchRequest().flush(page([summary()], 3, 60));
      fixture.detectChanges();

      buttonLabelled('Next')!.click();

      const request = searchRequest();
      expect(request.request.params.get('page')).toBe('1');
      request.flush(page([summary()], 3, 60));
    });
  });

  describe('the detail panel', () => {
    it('shows the lines, the address and the timeline', async () => {
      await render();
      await openDetail();

      expect(dom.textContent).toContain('CARROT-1KG');
      expect(dom.textContent).toContain('1 Example Street');
      expect(dom.textContent).toContain('Order placed');
    });

    /**
     * The timeline is the only place internalNote is readable at all — the
     * customer's tracking endpoint does not carry it — so the column exists
     * and is labelled as staff-only.
     */
    it('distinguishes the customer-facing reason from the internal note', async () => {
      await render();
      await openDetail({
        timeline: [
          {
            id: 'h-2',
            fromStatus: 'PENDING',
            toStatus: 'CANCELLED',
            reason: 'We could not fulfil this order',
            internalNote: 'Warehouse mis-picked',
            changedBy: 'staff-1',
            occurredAt: '2026-11-18T10:00:00Z',
          },
        ],
      });

      expect(dom.textContent).toContain('Reason (customer sees this)');
      expect(dom.textContent).toContain('Internal note');
      expect(dom.textContent).toContain('We could not fulfil this order');
      expect(dom.textContent).toContain('Warehouse mis-picked');
    });
  });

  describe('allowed transitions', () => {
    /** THE EXPECTED RESULT: only what the server allows is offered. */
    it('renders one button per allowed transition and no others', async () => {
      await render();
      await openDetail({ status: 'CONFIRMED', allowedTransitions: ['PROCESSING', 'CANCELLED'] });

      expect(advancementButtons()).toEqual(['Mark PROCESSING', 'Mark CANCELLED']);
    });

    /**
     * THE TEST A PAGE WITH ITS OWN STATE MACHINE WOULD FAIL. SHIPPED has no
     * cancel edge — a parcel in transit cannot be un-sent — and the page knows
     * this only because the server said so.
     */
    it('offers no cancellation on a shipped order', async () => {
      await render({ rows: [summary({ status: 'SHIPPED' })] });
      await openDetail({ status: 'SHIPPED', allowedTransitions: ['DELIVERED'] });

      expect(advancementButtons()).toEqual(['Mark DELIVERED']);
      expect(buttonLabelled('Mark CANCELLED')).toBeUndefined();
    });

    /**
     * DELIVERED → PAID, because Cash on Delivery settles after arrival. A page
     * reasoning from the status names would treat DELIVERED as terminal.
     */
    it('offers payment on a delivered order', async () => {
      await render({ rows: [summary({ status: 'DELIVERED' })] });
      await openDetail({ status: 'DELIVERED', allowedTransitions: ['PAID'] });

      expect(advancementButtons()).toEqual(['Mark PAID']);
    });

    /**
     * THE DECISIVE ONE. An allowedTransitions no real state machine would
     * produce still drives the buttons — proving the page reads the field
     * rather than consulting a graph of its own.
     */
    it('follows the server even when the list is unexpected', async () => {
      await render();
      await openDetail({ status: 'CONFIRMED', allowedTransitions: ['REFUNDED'] });

      expect(advancementButtons()).toEqual(['Mark REFUNDED']);
    });

    it('says so when an order is terminal', async () => {
      await render({ rows: [summary({ status: 'REFUNDED' })] });
      await openDetail({ status: 'REFUNDED', allowedTransitions: [] });

      expect(advancementButtons()).toEqual([]);
      expect(dom.textContent).toContain('is a final status');
    });

    it('hides advancement entirely from an account without order:update', async () => {
      await render({ permissions: ['order:read'] });
      await openDetail();

      expect(advancementButtons()).toEqual([]);
      // But the detail is still readable.
      expect(dom.textContent).toContain('CARROT-1KG');
    });
  });

  describe('advancing an order', () => {
    /** "with confirmation" is the task's own wording. */
    it('asks for confirmation before changing anything', async () => {
      await render();
      await openDetail();

      buttonLabelled('Mark PROCESSING')!.click();
      fixture.detectChanges();

      // http.verify() in afterEach confirms no request was made yet.
      expect(dom.textContent).toContain('Mark MS-0001 as PROCESSING?');
    });

    it('patches the status with both text fields separated', async () => {
      await render();
      await openDetail();

      buttonLabelled('Mark PROCESSING')!.click();
      fixture.detectChanges();
      setInput('#changeReason', 'Picking started');
      const note = dom.querySelector<HTMLTextAreaElement>('#changeNote')!;
      note.value = 'Assigned to bay 3';
      note.dispatchEvent(new Event('input'));
      fixture.detectChanges();

      buttonLabelled('Confirm')!.click();

      const request = http.expectOne({ method: 'PATCH', url: `${ORDERS}/o-1/status` });
      expect(request.request.body).toEqual({
        status: 'PROCESSING',
        reason: 'Picking started',
        internalNote: 'Assigned to bay 3',
      });

      request.flush(detail({ status: 'PROCESSING', allowedTransitions: ['SHIPPED', 'CANCELLED'] }));
      searchRequest().flush(page([summary({ status: 'PROCESSING' })]));
      fixture.detectChanges();

      expect(dom.textContent).toContain('is now PROCESSING');
    });

    /**
     * An empty reason is omitted rather than sent blank — it would appear as an
     * empty entry on the customer's tracking timeline.
     */
    it('omits empty text rather than sending blanks', async () => {
      await render();
      await openDetail();

      buttonLabelled('Mark PROCESSING')!.click();
      fixture.detectChanges();
      buttonLabelled('Confirm')!.click();

      const request = http.expectOne({ method: 'PATCH', url: `${ORDERS}/o-1/status` });
      expect(request.request.body).toEqual({ status: 'PROCESSING' });

      request.flush(detail({ status: 'PROCESSING', allowedTransitions: ['SHIPPED'] }));
      searchRequest().flush(page([summary()]));
    });

    /**
     * The new transitions come from the RESPONSE, so the buttons refresh from
     * the server rather than being recomputed locally.
     */
    it('adopts the transitions the response carries', async () => {
      await render();
      await openDetail();

      buttonLabelled('Mark PROCESSING')!.click();
      fixture.detectChanges();
      buttonLabelled('Confirm')!.click();

      http
        .expectOne({ method: 'PATCH', url: `${ORDERS}/o-1/status` })
        .flush(detail({ status: 'PROCESSING', allowedTransitions: ['SHIPPED', 'CANCELLED'] }));
      searchRequest().flush(page([summary({ status: 'PROCESSING' })]));
      fixture.detectChanges();

      expect(advancementButtons()).toEqual(['Mark SHIPPED', 'Mark CANCELLED']);
    });

    /** Cautions come from the state machine's recorded reasoning. */
    it('warns before cancelling a confirmed order', async () => {
      await render();
      await openDetail();

      buttonLabelled('Mark CANCELLED')!.click();
      fixture.detectChanges();

      expect(dom.querySelector('.alert-warning')?.textContent).toContain('need a refund');
    });

    it('warns that shipping cannot be undone', async () => {
      await render({ rows: [summary({ status: 'PROCESSING' })] });
      await openDetail({ status: 'PROCESSING', allowedTransitions: ['SHIPPED', 'CANCELLED'] });

      buttonLabelled('Mark SHIPPED')!.click();
      fixture.detectChanges();

      expect(dom.querySelector('.alert-warning')?.textContent).toContain('cannot be cancelled');
    });

    it('surfaces a refused transition', async () => {
      await render();
      await openDetail();

      buttonLabelled('Mark PROCESSING')!.click();
      fixture.detectChanges();
      buttonLabelled('Confirm')!.click();

      http.expectOne({ method: 'PATCH', url: `${ORDERS}/o-1/status` }).flush(
        { code: 'ILLEGAL_TRANSITION', message: 'CONFIRMED cannot become PROCESSING.' },
        { status: 409, statusText: 'Conflict' },
      );
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent).toContain(
        'CONFIRMED cannot become PROCESSING.',
      );
    });
  });

  /** Every status is a legitimate filter, including terminal ones. */
  it('offers all eight statuses as search filters', async () => {
    await render();

    const options = Array.from(
      dom.querySelectorAll<HTMLOptionElement>('#searchStatus option'),
    ).map((option) => option.value);

    expect(options).toEqual([
      '',
      'PENDING',
      'PAID',
      'CONFIRMED',
      'PROCESSING',
      'SHIPPED',
      'DELIVERED',
      'CANCELLED',
      'REFUNDED',
    ]);
  });

  it('explains a failed search', async () => {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(['order:read']);

    fixture = TestBed.createComponent(OrdersPage);
    fixture.detectChanges();
    searchRequest().flush(null, { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;

    expect(dom.querySelector('.alert-danger')).toBeTruthy();
  });
});
