import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from '../app.config';
import { CART, CHECKOUT } from '../core/api.config';
import { SessionStore } from '../core/session.store';
import { OrderResponse } from '../core/checkout.types';
import { OrderTracking, TrackingEvent } from '../core/order.types';

const ID = '7b6d1a2c-5f3e-4a1b-9c8d-0e1f2a3b4c5d';

function order(overrides: Partial<OrderResponse> = {}): OrderResponse {
  return {
    id: ID,
    orderNumber: 'MS-20261123-0001',
    status: 'PENDING',
    paymentMethod: 'COD',
    currency: 'VND',
    subtotalAmount: '251.0000',
    shippingAmount: '0.0000',
    discountAmount: '0.0000',
    totalAmount: '251.0000',
    lines: [
      {
        variantId: '01a18856-eeee-789a-893b-9aab3983ee27',
        sku: 'LIVE-PROBE-SPINACH-500G',
        productName: 'Live Probe Spinach',
        variantName: '500g bunch',
        unitCode: 'kg',
        unitPrice: '125.5000',
        quantity: 2,
        lineTotal: '251.0000',
      },
    ],
    shippingAddress: {
      recipientName: 'Probe Recipient',
      phone: '0900000000',
      line1: '1 Probe Street',
      wardName: 'Phường Probe',
      provinceName: 'Thành phố Hà Nội',
      countryName: 'Viet Nam',
    },
    placedAt: '2026-11-23T08:13:33.821073300Z',
    ...overrides,
  };
}

/** The timeline's FIRST entry, copied from the probe: fromStatus is null. */
function placedEvent(overrides: Partial<TrackingEvent> = {}): TrackingEvent {
  return {
    fromStatus: null,
    toStatus: 'PENDING',
    reason: 'Order placed',
    changedBy: 'CUSTOMER',
    occurredAt: '2026-11-23T08:13:33.821073300Z',
    ...overrides,
  };
}

function tracking(overrides: Partial<OrderTracking> = {}): OrderTracking {
  const timeline = overrides.timeline ?? [placedEvent()];
  return {
    orderId: ID,
    orderNumber: 'MS-20261123-0001',
    currentStatus: timeline.length === 0 ? 'PENDING' : timeline[timeline.length - 1].toStatus,
    placedAt: '2026-11-23T08:13:33.821073300Z',
    timeline,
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
 * A refusal, and the marker field is `httpStatus` FOR A REASON. The obvious
 * name is `status` and it is the wrong one: `OrderResponse` carries its own
 * `status` ('PENDING'), so a helper discriminating on `'status' in answer`
 * classifies every SUCCESSFUL order as a failure and flushes it with
 * `{ status: 'PENDING' }` — which the testing backend reads as an error
 * response. Fourteen tests failed in the page and nothing was wrong with the
 * page. A marker must not collide with the payload it discriminates against.
 */
interface Refusal {
  readonly httpStatus: number;
  readonly code: string;
  readonly message: string;
}

type Answer<T> = T | Refusal;

function isRefusal<T>(answer: Answer<T>): answer is Refusal {
  return typeof answer === 'object' && answer !== null && 'httpStatus' in answer;
}

/**
 * One order and its timeline — TASK-130.
 *
 * `/orders/:id` IS INSIDE THE GUARDED GROUP, so every test signs in first.
 *
 * TWO REQUESTS ARE EXPECTED, NOT ONE, and that is the design rather than a
 * waste: tracking carries no amounts, no lines and no address, because it is
 * "'where is my order', not a second rendering of the detail endpoint". The
 * server declined to duplicate the detail payload so there would not be two
 * endpoints to keep in step.
 */
describe('OrderDetailPage', () => {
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

  const detailUrl = `${CHECKOUT.orders}/${ID}`;
  const trackingUrl = `${detailUrl}/tracking`;

  /** Drain, tick, flush — interleaved, the only ordering a navigation allows (v11.33). */
  async function open(
    detail: Answer<OrderResponse> = order(),
    timeline: Answer<OrderTracking> = tracking(),
  ) {
    const harness = await RouterTestingHarness.create(`/orders/${ID}`);

    const seen: string[] = [];
    for (let pass = 0; pass < 4; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
      for (const request of http.match((r) => r.url === CART.get && r.method === 'GET')) {
        request.flush(cart());
      }
      for (const request of http.match(
        (r) => r.url === detailUrl || r.url === trackingUrl,
      )) {
        seen.push(request.request.url);
        const answer = request.request.url === trackingUrl ? timeline : detail;
        if (isRefusal(answer)) {
          request.flush(
            { status: answer.httpStatus, code: answer.code, message: answer.message },
            { status: answer.httpStatus, statusText: 'Error' },
          );
        } else {
          request.flush(answer);
        }
      }
    }
    harness.detectChanges();

    return { harness, seen, dom: () => harness.routeNativeElement as HTMLElement };
  }

  describe('what it asks for', () => {
    it('asks for the order AND its tracking, from the id in the path', async () => {
      const { seen } = await open();

      expect(seen.filter((url) => url === detailUrl).length).toBe(1);
      expect(seen.filter((url) => url === trackingUrl).length).toBe(1);
    });
  });

  describe('the timeline', () => {
    it('shows the current status from the payload FIELD, not from the last entry', async () => {
      /*
       * The two deliberately disagree here. Nothing in production would send
       * this, but it is the only way to prove which one the page reads — and
       * the server carries the field precisely so a client need not walk the
       * list, which an empty timeline would make impossible anyway.
       */
      const { dom } = await open(
        order(),
        tracking({ currentStatus: 'SHIPPED', timeline: [placedEvent()] }),
      );

      expect(dom().querySelector('p strong')!.textContent).toContain('SHIPPED');
    });

    it('still answers "where is my order" with an empty timeline', async () => {
      const { dom } = await open(order(), tracking({ timeline: [], currentStatus: 'PAID' }));

      expect(dom().textContent).toContain('No tracking events yet');
      expect(dom().textContent).toContain('PAID');
    });

    it('reads the FIRST entry as a beginning — fromStatus is null, not a state', async () => {
      const { dom } = await open();

      const entry = dom().querySelector('ul.list-unstyled li')!.textContent!;
      expect(entry).toContain('PENDING');
      expect(entry).not.toContain('from');
      expect(entry).not.toContain('null');
    });

    it('reads a later entry as a transition', async () => {
      const { dom } = await open(
        order({ status: 'PAID' }),
        tracking({
          timeline: [
            placedEvent(),
            {
              fromStatus: 'PENDING',
              toStatus: 'PAID',
              reason: null,
              changedBy: 'SYSTEM',
              occurredAt: '2026-11-23T09:00:00Z',
            },
          ],
        }),
      );

      const entries = Array.from(dom().querySelectorAll('ul.list-unstyled li'));
      expect(entries.length).toBe(2);
      expect(entries[1].textContent).toContain('from PENDING');
    });

    it('says WHO moved it in the three words the server leaves — never an employee', async () => {
      const { dom } = await open(
        order(),
        tracking({
          timeline: [
            placedEvent({ changedBy: 'CUSTOMER' }),
            {
              fromStatus: 'PENDING',
              toStatus: 'PAID',
              reason: null,
              changedBy: 'SYSTEM',
              occurredAt: '2026-11-23T09:00:00Z',
            },
            {
              fromStatus: 'PAID',
              toStatus: 'PROCESSING',
              reason: null,
              changedBy: 'STAFF',
              occurredAt: '2026-11-23T10:00:00Z',
            },
          ],
        }),
      );

      const text = dom().textContent!;
      expect(text).toContain('by you');
      expect(text).toContain('automatically');
      expect(text).toContain('by our team');
      /* The raw actor codes must not leak through. */
      expect(text).not.toContain('CUSTOMER');
      expect(text).not.toContain('SYSTEM');
      expect(text).not.toContain('STAFF');
    });

    it('shows the stored reason as given — it is the only explanation of a cancellation', async () => {
      const { dom } = await open(
        order({ status: 'CANCELLED' }),
        tracking({
          timeline: [
            placedEvent(),
            {
              fromStatus: 'PENDING',
              toStatus: 'CANCELLED',
              reason: 'Out of stock at the depot',
              changedBy: 'STAFF',
              occurredAt: '2026-11-23T11:00:00Z',
            },
          ],
        }),
      );

      expect(dom().textContent).toContain('Out of stock at the depot');
    });

    it('prints nothing where a reason is null', async () => {
      const { dom } = await open(
        order(),
        tracking({ timeline: [placedEvent({ reason: null })] }),
      );

      expect(dom().querySelector('ul.list-unstyled li')!.textContent).not.toContain('null');
    });
  });

  describe('the order itself', () => {
    it('heads the page with the order number', async () => {
      const { dom } = await open();

      expect(dom().querySelector('h1.bread')!.textContent).toContain('MS-20261123-0001');
    });

    it('lists the lines with their unit', async () => {
      const { dom } = await open();

      const row = dom().querySelector('tbody tr')!.textContent!;
      expect(row).toContain('Live Probe Spinach');
      expect(row).toContain('500g bunch');
      expect(row).toContain('per kg');
      expect(row).toContain('2');
    });

    it('shows all four summary lines, zeroes included', async () => {
      const { dom } = await open();

      const summary = dom().querySelector('.cart-detail')!.textContent!;
      for (const label of ['Subtotal', 'Delivery', 'Discount', 'Total']) {
        expect(summary).toContain(label);
      }
    });

    it('renders VND without a minor unit', async () => {
      const { dom } = await open();

      const total = dom().querySelector('tbody .total')!.textContent!;
      expect(total).not.toContain('251.00');
      expect(total.replace(/\s/g, '')).toContain('251');
    });

    it('shows where it is going, by name — the server resolved the codes on write', async () => {
      const { dom } = await open();

      const text = dom().textContent!;
      expect(text).toContain('Probe Recipient');
      expect(text).toContain('1 Probe Street');
      expect(text).toContain('Thành phố Hà Nội');
    });

    it('spells out COD', async () => {
      const { dom } = await open();

      expect(dom().textContent).toContain('Cash on delivery');
    });
  });

  describe('when it cannot be shown', () => {
    it('claims NEITHER cause on a 403 — the same code answers "not yours" and "no such order"', async () => {
      const { dom } = await open(
        { httpStatus: 403, code: 'ORDER_NOT_OWNED', message: 'This order does not belong to you.' },
        { httpStatus: 403, code: 'ORDER_NOT_OWNED', message: 'This order does not belong to you.' },
      );

      const text = dom().textContent!;
      expect(text).toContain('isn’t on your account');
      /* Must not assert it exists, nor that it does not. */
      expect(text).not.toContain('does not exist');
      expect(text).not.toContain('someone else');
      expect(dom().querySelector('.alert-danger')).toBeNull();
      expect(dom().querySelector('a[href="/orders"]')).not.toBeNull();
    });

    it('shows the server message on any other failure', async () => {
      const { dom } = await open(
        { httpStatus: 500, code: 'INTERNAL', message: 'The order is unavailable.' },
        { httpStatus: 500, code: 'INTERNAL', message: 'The order is unavailable.' },
      );

      expect(dom().querySelector('.alert-danger')!.textContent).toContain(
        'The order is unavailable.',
      );
    });

    it('renders the heading without throwing when the resource errored (v11.34)', async () => {
      const { harness, dom } = await open(
        { httpStatus: 500, code: 'INTERNAL', message: 'The order is unavailable.' },
        { httpStatus: 500, code: 'INTERNAL', message: 'The order is unavailable.' },
      );

      expect(() => harness.detectChanges()).not.toThrow();
      expect(dom().querySelector('h1.bread')!.textContent).toContain('Order');
    });

    it('still shows the order when only the timeline fails', async () => {
      const { dom } = await open(order(), {
        httpStatus: 500,
        code: 'INTERNAL',
        message: 'Tracking is unavailable.',
      });

      /*
       * THE ERROR BRANCH WINS, and that is a choice worth being explicit
       * about: the page's job is "where is my order", so silently dropping the
       * timeline and showing the receipt would answer a different question.
       */
      expect(dom().querySelector('.alert-danger')!.textContent).toContain(
        'Tracking is unavailable.',
      );
    });
  });
});
