import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from '../app.config';
import { ADDRESS, CART, CHECKOUT } from '../core/api.config';
import { SessionStore } from '../core/session.store';
import { CustomerAddress } from '../core/address.types';
import { CheckoutQuote } from '../core/checkout.types';

const VARIANT = '01a18856-eeee-789a-893b-9aab3983ee27';

const ADDRESS_ROW: CustomerAddress = {
  id: 'a1',
  recipientName: 'Checkout Probe',
  phone: '0912345678',
  line1: '1 Probe Street',
  wardCode: '900101',
  wardName: 'DEV Ward Alpha (Ha Noi)',
  provinceCode: '01',
  provinceName: 'Ha Noi',
  countryCode: 'VN',
  countryName: 'Vietnam',
  isDefault: true,
  createdAt: 'x',
  updatedAt: 'x',
};

function cart(lines = 1) {
  return {
    lines:
      lines === 0
        ? []
        : [
            {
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
            },
          ],
    unknownVariantIds: [],
    currency: lines === 0 ? null : 'VND',
    lineCount: lines,
    totalQuantity: lines === 0 ? 0 : 2,
    total: '251.0000',
    availabilityKnown: true,
  };
}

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

const ORDER = {
  id: 'o1',
  orderNumber: 'MS-20261123-0001',
  status: 'PENDING',
  paymentMethod: 'COD' as const,
  currency: 'VND',
  subtotalAmount: '251.0000',
  shippingAmount: '0.0000',
  discountAmount: '0.0000',
  totalAmount: '251.0000',
  lines: QUOTE.lines,
  shippingAddress: QUOTE.shippingAddress,
  placedAt: 'x',
};

/**
 * Checkout — TASK-128.
 *
 * `/checkout` IS INSIDE TASK-123's GUARDED GROUP, so every test signs in
 * first; an anonymous harness is redirected to /login and never renders this.
 */
describe('CheckoutPage', () => {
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

  async function drain() {
    for (let pass = 0; pass < 3; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
    }
  }

  /** Opens /checkout and answers the cart, address and quote calls in order. */
  async function open(options: { addresses?: readonly CustomerAddress[]; lines?: number } = {}) {
    const harness = await RouterTestingHarness.create('/checkout');
    const addresses = options.addresses ?? [ADDRESS_ROW];
    const lineCount = options.lines ?? 1;

    for (let pass = 0; pass < 5; pass += 1) {
      await drain();
      for (const r of http.match((m) => m.url === CART.get && m.method === 'GET')) {
        r.flush(cart(lineCount));
      }
      for (const r of http.match((m) => m.url === ADDRESS.myAddresses && m.method === 'GET')) {
        r.flush(addresses);
      }
      for (const r of http.match((m) => m.url === CHECKOUT.preview)) {
        r.flush(QUOTE);
      }
    }
    harness.detectChanges();

    return { harness, dom: () => harness.routeNativeElement as HTMLElement };
  }

  async function settle(harness: { detectChanges: () => void }) {
    await drain();
    harness.detectChanges();
  }

  function button(dom: HTMLElement, label: string): HTMLButtonElement {
    return Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find((b) =>
      b.textContent?.includes(label),
    )!;
  }

  it('shows the saved address with its resolved names', async () => {
    const { dom } = await open();

    expect(dom().textContent).toContain('Checkout Probe');
    expect(dom().textContent).toContain('DEV Ward Alpha (Ha Noi)');
    expect(dom().textContent).toContain('Ha Noi');
    /* Names, not codes — the server resolved them on write. */
    expect(dom().textContent).not.toContain('900101');
  });

  it('preselects the default address', async () => {
    const { dom } = await open({
      addresses: [
        { ...ADDRESS_ROW, id: 'a2', recipientName: 'Second', isDefault: false },
        ADDRESS_ROW,
      ],
    });

    const chosen = Array.from(dom().querySelectorAll<HTMLInputElement>('input[name="address"]')).find(
      (r) => r.checked,
    );
    expect(chosen?.value).toBe('a1');
  });

  /**
   * THE SERVER-SIDE TOTAL CONFIRMATION the task asks for, and it is a real
   * call rather than a local sum: `CheckoutValidationService` is "the one
   * place a checkout is priced" (v9.7).
   */
  it('prices the order through the server', async () => {
    const { dom } = await open();

    expect(dom().textContent).toContain('Subtotal');
    expect(dom().textContent).toContain('Total');
    /* VND has no minor unit, so no decimals (v11.33). */
    expect(dom().querySelector('.total-price')?.textContent).toContain('251');
    expect(dom().querySelector('.total-price')?.textContent).not.toContain('.00');
  });

  /**
   * FOUR LINES HERE WHERE THE CART HAD ONE. The quote carries the breakdown
   * the cart response does not, and two of them are structurally zero while
   * shipping-service and promotion-service stay deferred. Shown rather than
   * hidden, because a zero delivery charge is worth confirming before
   * committing.
   */
  it('shows the breakdown the quote actually carries', async () => {
    const { dom } = await open();
    const summary = dom().querySelector('.cart-detail')!.textContent!;

    expect(summary).toContain('Subtotal');
    expect(summary).toContain('Delivery');
    expect(summary).toContain('Discount');
    expect(summary).toContain('Total');
  });

  describe('the payment method', () => {
    it('offers Cash on delivery, selected', async () => {
      const { dom } = await open();

      const cod = dom().querySelector<HTMLInputElement>('input[value="COD"]')!;
      expect(cod.checked).toBe(true);
      expect(cod.disabled).toBe(false);
    });

    /**
     * PAYPAL IS RENDERED AND DISABLED. order-service accepts it, but
     * payment-service can only do Cash on Delivery while Q-007 gates
     * TASK-104 — so a PayPal order would wait for a PaymentSucceeded nothing
     * can emit. TASK-129 enables it by deleting the attribute.
     */
    it('shows PayPal enabled, which TASK-129 turned on', async () => {
      /*
       * IT USED TO ASSERT `disabled`, and the flip is the point.
       *
       * TASK-128 rendered the control disabled because order-service would
       * have accepted a PAYPAL order that payment-service could not pay --
       * it would have sat PENDING waiting for a `PaymentSucceeded` nothing
       * could emit. Q-007 was answered in TASK-104 and TASK-105 to TASK-107
       * built the rest, so the shopper can now choose it.
       */
      const { dom } = await open();

      const paypal = dom().querySelector<HTMLInputElement>('input[value="PAYPAL"]')!;
      expect(paypal).toBeTruthy();
      expect(paypal.disabled).toBe(false);
      expect(dom().textContent).not.toContain('not available yet');
    })
  });

  describe('the address cascade', () => {
    /**
     * THREE DROPDOWNS, NOT FOUR. The description asks for a district tier;
     * Vietnam's 2025 reform abolished it and address-service's V2 dropped the
     * table (v7.2), so there is no endpoint and no column.
     */
    it('offers exactly three levels, with no district', async () => {
      const { harness, dom } = await open({ addresses: [] });
      http.match((m) => m.url === ADDRESS.countries).forEach((r) =>
        r.flush([{ code: 'VN', name: 'Vietnam', phoneCode: '+84' }]),
      );
      await settle(harness);

      expect(dom().querySelector('#countryCode')).toBeTruthy();
      expect(dom().querySelector('#provinceCode')).toBeTruthy();
      expect(dom().querySelector('#wardCode')).toBeTruthy();
      expect(dom().querySelector('#districtCode')).toBeNull();
      expect(dom().textContent?.toLowerCase()).not.toContain('district');

      http.match(() => true).forEach((r) => r.flush([]));
    });

    /** With no saved address the form opens by itself: there is nothing to pick. */
    it('opens the new-address form when there is nothing saved', async () => {
      const { dom } = await open({ addresses: [] });

      expect(dom().querySelector('.billing-form')).toBeTruthy();
      http.match(() => true).forEach((r) => r.flush([]));
    });

    /**
     * THE CODES ARE PARSED BEFORE THEY ARE SENT, and a break probe found this
     * untested: `AddressRequest` declares them Integer while the list
     * endpoints hand out canonical zero-padded STRINGS ("01"), so the page has
     * to convert. The request would in fact accept either — "Jackson coerces
     * '00001' to 1" — but nothing asserted the page did its half, and
     * address.service.spec.ts cannot cover it because it passes numbers in
     * itself.
     *
     * Asserted on the TYPE rather than the value: `"01"` and `1` both read as
     * 1 once coerced, so comparing values would pass either way.
     */
    it('parses the hierarchy codes to numbers before sending', async () => {
      const { harness, dom } = await open({ addresses: [] });
      http.match((m) => m.url === ADDRESS.countries).forEach((r) =>
        r.flush([{ code: 'VN', name: 'Vietnam', phoneCode: '+84' }]),
      );
      await settle(harness);

      http.match((m) => m.url === ADDRESS.provinces('VN')).forEach((r) =>
        r.flush([{ code: '01', name: 'Ha Noi', type: 'Thanh pho' }]),
      );
      await settle(harness);

      const province = dom().querySelector<HTMLSelectElement>('#provinceCode')!;
      province.value = '01';
      province.dispatchEvent(new Event('change'));
      await settle(harness);

      http.match((m) => m.url === ADDRESS.wards('01')).forEach((r) =>
        r.flush([{ code: '900101', name: 'DEV Ward Alpha (Ha Noi)', type: 'DEV-FIXTURE' }]),
      );
      await settle(harness);

      const set = (selector: string, value: string) => {
        const field = dom().querySelector<HTMLInputElement | HTMLSelectElement>(selector)!;
        field.value = value;
        field.dispatchEvent(new Event('input'));
        field.dispatchEvent(new Event('change'));
      };
      set('#recipientName', 'Checkout Probe');
      set('#phone', '0912345678');
      set('#line1', '1 Probe Street');
      set('#wardCode', '900101');
      await settle(harness);

      dom().querySelector('form')!.dispatchEvent(new Event('submit'));
      await settle(harness);

      const post = http.expectOne((m) => m.url === ADDRESS.myAddresses && m.method === 'POST');
      const body = post.request.body as Record<string, unknown>;
      expect(typeof body['provinceCode']).toBe('number');
      expect(typeof body['wardCode']).toBe('number');
      expect(body['provinceCode']).toBe(1);
      expect(body['wardCode']).toBe(900101);

      post.flush({ ...ADDRESS_ROW, id: 'a9' });
      await settle(harness);
      http.match(() => true).forEach((r) => r.flush(QUOTE));
    });

    it('mirrors the server’s phone pattern before the round trip', async () => {
      const { harness, dom } = await open({ addresses: [] });
      http.match((m) => m.url === ADDRESS.countries).forEach((r) => r.flush([]));
      await settle(harness);

      const phone = dom().querySelector<HTMLInputElement>('#phone')!;
      phone.value = 'not-a-phone';
      phone.dispatchEvent(new Event('input'));
      dom().querySelector('form')!.dispatchEvent(new Event('submit'));
      await settle(harness);

      expect(dom().textContent).toContain('Vietnamese number');
      /* Nothing was sent: the form refused it first. */
      http.expectNone((m) => m.url === ADDRESS.myAddresses && m.method === 'POST');
      http.match(() => true).forEach((r) => r.flush([]));
    });
  });

  describe('placing the order', () => {
    it('sends the idempotency key and confirms with the order number', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Place order').click();
      await settle(harness);

      const request = http.expectOne(CHECKOUT.orders);
      expect(request.request.headers.get('Idempotency-Key')).toBeTruthy();
      expect(request.request.body).toEqual({
        addressId: 'a1',
        paymentMethod: 'COD',
        expectedPrices: [{ variantId: VARIANT, unitPrice: '125.5000' }],
      });
      request.flush(ORDER, { status: 201, statusText: 'Created' });
      http.match((m) => m.url === CART.get).forEach((r) => r.flush(cart(0)));
      await settle(harness);

      expect(dom().textContent).toContain('MS-20261123-0001');
      expect(dom().textContent).toContain('your order is placed');
    });

    /**
     * THE SAME KEY ON A RETRY, which is what makes a double-tap return the
     * original order rather than creating a second. A key minted per click
     * would defeat the mechanism entirely.
     */
    it('reuses the same key across attempts', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Place order').click();
      await settle(harness);
      const first = http.expectOne(CHECKOUT.orders);
      const key = first.request.headers.get('Idempotency-Key');
      first.flush(null, { status: 500, statusText: 'Server Error' });
      await settle(harness);

      button(dom(), 'Place order').click();
      await settle(harness);
      const second = http.expectOne(CHECKOUT.orders);

      expect(second.request.headers.get('Idempotency-Key')).toBe(key);
      second.flush(ORDER, { status: 200, statusText: 'OK' });
      http.match((m) => m.url === CART.get).forEach((r) => r.flush(cart(0)));
    });

    it('cannot be placed before a quote exists', async () => {
      const { dom } = await open({ addresses: [] });

      expect(button(dom(), 'Place order').disabled).toBe(true);
      http.match(() => true).forEach((r) => r.flush([]));
    });
  });

  describe('the eight rejections', () => {
    /**
     * SIX OF THE EIGHT ARE CART PROBLEMS, not form problems — a changed price
     * is fixed by going back, not by editing an address. They are reported
     * with that door rather than beside a field the shopper cannot correct.
     */
    it('sends a PRICE_CHANGED back to the cart', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Place order').click();
      await settle(harness);

      http.expectOne(CHECKOUT.orders).flush(
        {
          status: 409,
          code: 'PRICE_CHANGED',
          message: 'The price of "Live Probe Spinach" has changed. Please review your cart and try again.',
        },
        { status: 409, statusText: 'Conflict' },
      );
      await settle(harness);

      expect(dom().querySelector('.alert-warning')?.textContent).toContain('has changed');
      expect(dom().textContent).toContain('Review my cart');
    });

    it('sends an INSUFFICIENT_STOCK back to the cart too', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Place order').click();
      await settle(harness);
      http.expectOne(CHECKOUT.orders).flush(
        { status: 409, code: 'INSUFFICIENT_STOCK', message: 'Not enough stock.' },
        { status: 409, statusText: 'Conflict' },
      );
      await settle(harness);

      expect(dom().querySelector('.alert-warning')?.textContent).toContain('Not enough stock.');
    });

    /**
     * NO_ADDRESS_ON_FILE IS A FORM PROBLEM and is the one rejection that
     * opens the new-address form, because that is the remedy. It is distinct
     * from ADDRESS_NOT_OWNED "because the remedy differs" (v9.7).
     */
    it('opens the address form on NO_ADDRESS_ON_FILE', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Place order').click();
      await settle(harness);
      http.expectOne(CHECKOUT.orders).flush(
        {
          status: 409,
          code: 'NO_ADDRESS_ON_FILE',
          message: 'Add a delivery address before checking out.',
        },
        { status: 409, statusText: 'Conflict' },
      );
      await settle(harness);

      expect(dom().querySelector('.alert-danger')?.textContent).toContain('Add a delivery address');
      expect(dom().querySelector('.billing-form')).toBeTruthy();
      http.match(() => true).forEach((r) => r.flush([]));
    });
  });

  it('offers nothing to buy with an empty cart', async () => {
    const { dom } = await open({ lines: 0 });

    expect(dom().textContent).toContain('Your cart is empty');
    expect(button(dom(), 'Place order')).toBeUndefined();
  });
});
