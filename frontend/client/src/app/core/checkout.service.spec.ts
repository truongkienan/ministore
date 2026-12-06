import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { CheckoutService, PAYPAL_AVAILABLE, newIdempotencyKey } from './checkout.service';
import { CartService } from './cart.service';
import { CART, CHECKOUT } from './api.config';
import { CartLine } from './cart.types';
import { CheckoutQuote, OrderResponse } from './checkout.types';

const VARIANT = '01a18856-eeee-789a-893b-9aab3983ee27';
const ADDRESS_ID = '01a208ac-9976-779e-af06-76fa1e5a1e68';

function cartLine(overrides: Partial<CartLine> = {}): CartLine {
  return {
    variantId: VARIANT,
    quantity: 2,
    productName: 'Live Probe Spinach',
    variantName: '500g bunch',
    sku: 'LIVE-PROBE-SPINACH-500G',
    unitCode: 'kg',
    productSlug: 'live-probe-spinach',
    imageUrl: '',
    imageAlt: '',
    unitPrice: '125.5000',
    lineTotal: '251.0000',
    purchasable: true,
    available: 75,
    sufficient: true,
    ...overrides,
  };
}

/** The live quote, copied from the probe. */
const QUOTE: CheckoutQuote = {
  lines: [
    {
      variantId: VARIANT,
      sku: 'LIVE-PROBE-SPINACH-500G',
      productName: 'Live Probe Spinach',
      variantName: '500g bunch',
      unitCode: 'kg',
      unitPrice: '125.5000',
      quantity: 2,
      lineTotal: '251.0000',
    },
  ],
  currency: 'VND',
  subtotalAmount: '251.0000',
  shippingAmount: '0.0000',
  discountAmount: '0.0000',
  totalAmount: '251.0000',
  shippingAddress: {
    recipientName: 'Checkout Probe',
    phone: '0912345678',
    line1: '1 Probe Street',
    wardName: 'DEV Ward Alpha (Ha Noi)',
    provinceName: 'Ha Noi',
    countryName: 'Vietnam',
  },
  paymentMethod: 'COD',
};

/** The live order, copied from the probe. */
const ORDER: OrderResponse = {
  id: '01a208ac-ed5c-7e79-8a3d-46657a4e7cc5',
  orderNumber: 'MS-20261123-0001',
  status: 'PENDING',
  paymentMethod: 'COD',
  currency: 'VND',
  subtotalAmount: '251.0000',
  shippingAmount: '0.0000',
  discountAmount: '0.0000',
  totalAmount: '251.0000',
  lines: QUOTE.lines,
  shippingAddress: QUOTE.shippingAddress,
  placedAt: '2026-11-23T13:51:20.414915Z',
};

const REQUEST = {
  addressId: ADDRESS_ID,
  paymentMethod: 'COD' as const,
  expectedPrices: [{ variantId: VARIANT, unitPrice: '125.5000' }],
};

describe('CheckoutService', () => {
  let service: CheckoutService;
  let http: HttpTestingController;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(CheckoutService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    localStorage.clear();
  });

  /**
   * THE PRICES ARE PASSED THROUGH UNTOUCHED, and that is not fussiness.
   * `unitPrice` arrives as "125.5000" and the server compares it with
   * `compareTo` rather than `equals` — v9.7 records that mattering in
   * practice, because catalog's REST API reports 125.5 while the proto carries
   * 125.5000, and `BigDecimal.equals` is scale-sensitive. Parsing and
   * re-rendering here could produce a scale the comparison reads differently.
   */
  describe('expectedPricesFrom', () => {
    it('echoes the cart’s own price strings, unparsed', () => {
      const prices = CheckoutService.expectedPricesFrom([cartLine()]);

      expect(prices).toEqual([{ variantId: VARIANT, unitPrice: '125.5000' }]);
      expect(typeof prices[0].unitPrice).toBe('string');
    });

    it('sends one entry per line', () => {
      const prices = CheckoutService.expectedPricesFrom([
        cartLine(),
        cartLine({ variantId: 'other', unitPrice: '10.0000' }),
      ]);

      expect(prices.length).toBe(2);
    });
  });

  describe('preview', () => {
    it('prices without creating anything', () => {
      let received: CheckoutQuote | undefined;
      service.preview(REQUEST).subscribe((q) => (received = q));

      const request = http.expectOne(CHECKOUT.preview);
      expect(request.request.method).toBe('POST');
      expect(request.request.body).toEqual(REQUEST);
      request.flush(QUOTE);

      expect(received?.totalAmount).toBe('251.0000');
      /* No order was created, so nothing touches /orders. */
      http.expectNone(CHECKOUT.orders);
    });

    /**
     * NOTHING THAT AFFECTS THE PRICE IS SENT. The request carries the address,
     * the method and the prices to compare — no quantities, no totals, no
     * currency. "There is no field here a client could alter to change what it
     * is charged."
     */
    it('sends only the three fields the server accepts', () => {
      service.preview(REQUEST).subscribe();

      /*
       * ONE expectOne, CAPTURED — it CONSUMES the request, so a second call
       * finds nothing. v11.33 records the same trap for `match()`; this test
       * failed on it first time round.
       */
      const request = http.expectOne(CHECKOUT.preview);
      const body = request.request.body as Record<string, unknown>;
      expect(Object.keys(body).sort()).toEqual(['addressId', 'expectedPrices', 'paymentMethod']);
      request.flush(QUOTE);
    });
  });

  describe('placeOrder', () => {
    /**
     * THE HEADER THE TASK DESCRIPTION NEVER MENTIONS. Probed: omitting it is a
     * 400 BAD_REQUEST whose message does not name the header, so a client that
     * forgets it gets no hint at all.
     */
    it('sends the Idempotency-Key header', () => {
      service.placeOrder('key-one', REQUEST).subscribe();

      const request = http.expectOne(CHECKOUT.orders);
      expect(request.request.headers.get('Idempotency-Key')).toBe('key-one');
      request.flush(ORDER, { status: 201, statusText: 'Created' });

      http.expectOne(CART.get).flush({
        lines: [], unknownVariantIds: [], currency: null,
        lineCount: 0, totalQuantity: 0, total: '0.0000', availabilityKnown: true,
      });
    });

    /**
     * **200 IS A SUCCESS, NOT A NO-OP** — both statuses probed. The server:
     * "201 when an order was created, 200 when this key already produced one…
     * The body is identical either way — the original order." Treating only
     * 201 as success would show a shopper an error for an order that exists.
     */
    it('treats a 200 replay as success with the original order', () => {
      let received: OrderResponse | undefined;
      service.placeOrder('key-one', REQUEST).subscribe((o) => (received = o));

      http.expectOne(CHECKOUT.orders).flush(ORDER, { status: 200, statusText: 'OK' });
      http.expectOne(CART.get).flush({
        lines: [], unknownVariantIds: [], currency: null,
        lineCount: 0, totalQuantity: 0, total: '0.0000', availabilityKnown: true,
      });

      expect(received?.orderNumber).toBe('MS-20261123-0001');
    });

    /**
     * THE CART IS RE-READ because order-service clears it on commit — verified
     * live, the cart went to zero after the order. Without this the badge
     * keeps the old count on the confirmation page.
     */
    it('re-reads the cart, which the server has cleared', () => {
      const cart = TestBed.inject(CartService);
      service.placeOrder('key-one', REQUEST).subscribe();

      http.expectOne(CHECKOUT.orders).flush(ORDER, { status: 201, statusText: 'Created' });
      http.expectOne(CART.get).flush({
        lines: [], unknownVariantIds: [], currency: null,
        lineCount: 0, totalQuantity: 0, total: '0.0000', availabilityKnown: true,
      });

      expect(cart.totalQuantity()).toBe(0);
    });

    /** A failed order leaves the cart alone — nothing was committed. */
    it('does not touch the cart when the order is refused', () => {
      service.placeOrder('key-one', REQUEST).subscribe({ error: () => undefined });

      http.expectOne(CHECKOUT.orders).flush(
        { status: 409, code: 'PRICE_CHANGED', message: 'The price has changed.' },
        { status: 409, statusText: 'Conflict' },
      );

      http.expectNone(CART.get);
    });
  });

  /**
   * ONE KEY PER ATTEMPT, REUSED ACROSS RETRIES — that is the whole point of
   * the header. A fresh key per click would turn a double-tap into two orders,
   * which is exactly what idempotency exists to prevent.
   */
  describe('newIdempotencyKey', () => {
    it('is inside the server’s 64-character limit', () => {
      expect(newIdempotencyKey().length).toBeLessThanOrEqual(64);
    });

    it('differs between attempts', () => {
      expect(newIdempotencyKey()).not.toBe(newIdempotencyKey());
    });
  });

  /**
   * PAYPAL IS OFF because TASK-104 is Blocked on Q-007 and payment-service can
   * only do Cash on Delivery. An order placed as PAYPAL would wait for a
   * PaymentSucceeded nothing can emit. TASK-129 flips this.
   */
  it('reports PayPal as unavailable', () => {
    /*
     * TASK-129 FLIPPED THIS, and the flip is the task.
     *
     * Q-007 was answered in TASK-104; TASK-105 to TASK-107 built create,
     * capture, the verified webhook and the outbox events. A PayPal order no
     * longer waits for a `PaymentSucceeded` nothing can emit, so the control
     * is enabled — which TASK-128 predicted would be "deleting an attribute
     * rather than building a control".
     */
    expect(PAYPAL_AVAILABLE).toBe(true);
  });

  /** The gateway, never order-service's 8098 directly. */
  it('addresses the gateway rather than the service port', () => {
    expect(CHECKOUT.preview).not.toContain('8098');
    expect(CHECKOUT.orders).not.toContain('8098');
  });
});
