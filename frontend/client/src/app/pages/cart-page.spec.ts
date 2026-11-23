import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from '../app.config';
import { CART } from '../core/api.config';
import { CartLine, CartResponse } from '../core/cart.types';

const VARIANT = '01a18856-eeee-789a-893b-9aab3983ee27';
const OTHER = '01a18856-eeee-789a-893b-9aab3983ee99';

/** A live line, copied from the real response. */
function line(overrides: Partial<CartLine> = {}): CartLine {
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

function cart(overrides: Partial<CartResponse> = {}): CartResponse {
  const lines = overrides.lines ?? [line()];
  return {
    lines,
    unknownVariantIds: [],
    currency: lines.length === 0 ? null : 'VND',
    lineCount: lines.length,
    totalQuantity: lines.reduce((sum, l) => sum + l.quantity, 0),
    total: '251.0000',
    availabilityKnown: true,
    ...overrides,
  };
}

/**
 * The cart page — TASK-126.
 *
 * Every response shape here was taken from a live call through the gateway,
 * including the sentinels that differ from the shop card's: `imageUrl` is an
 * EMPTY STRING rather than null, the money fields are decimal STRINGS, and
 * `currency` is null for an empty cart.
 */
describe('CartPage', () => {
  let http: HttpTestingController;
  let app: ApplicationRef;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    app = TestBed.inject(ApplicationRef);
  });

  afterEach(() => localStorage.clear());

  async function open(body: CartResponse | 'error' = cart()) {
    const harness = await RouterTestingHarness.create('/cart');

    for (let pass = 0; pass < 4; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
      for (const request of http.match((r) => r.url === CART.get && r.method === 'GET')) {
        if (body === 'error') {
          request.flush(
            { status: 500, code: 'INTERNAL', message: 'The cart is unavailable.' },
            { status: 500, statusText: 'Server Error' },
          );
        } else {
          request.flush(body);
        }
      }
    }
    harness.detectChanges();

    return { harness, dom: () => harness.routeNativeElement as HTMLElement };
  }

  async function settle(harness: { detectChanges: () => void }) {
    for (let pass = 0; pass < 3; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
    }
    harness.detectChanges();
  }

  function rows(dom: HTMLElement): HTMLElement[] {
    return Array.from(dom.querySelectorAll('.cart-list tbody tr'));
  }

  it('renders one row per line, with the template’s own cells', async () => {
    const { dom } = await open();

    expect(rows(dom()).length).toBe(1);
    expect(dom().querySelector('.product-name')?.textContent).toContain('Live Probe Spinach');
    expect(dom().querySelector('.product-name')?.textContent).toContain('500g bunch');
    expect(dom().querySelector('.product-remove')).toBeTruthy();
    expect(dom().querySelector('.image-prod')).toBeTruthy();
  });

  /** VND has no minor unit, so these must not show decimals (v11.33). */
  it('formats the money in the cart’s own currency', async () => {
    const { dom } = await open();

    expect(dom().querySelector('.price')?.textContent).toContain('126');
    expect(dom().querySelector('.price')?.textContent).not.toContain('.50');
    expect(dom().querySelector('.total-price')?.textContent).toContain('251');
  });

  /** EMPTY STRING here, not null — unlike the shop card, for the same concept. */
  it('falls back to the template’s photography for a line with no image', async () => {
    const { dom } = await open();

    expect(dom().querySelector<HTMLImageElement>('.image-prod img')!.getAttribute('src')).toBe(
      'images/product-1.jpg',
    );
  });

  it('uses the real image when the line has one', async () => {
    const { dom } = await open(cart({ lines: [line({ imageUrl: '/media/kale.jpg' })] }));

    expect(dom().querySelector<HTMLImageElement>('.image-prod img')!.getAttribute('src')).toBe(
      '/media/kale.jpg',
    );
  });

  it('links each line back to its product', async () => {
    const { dom } = await open();

    expect(dom().querySelector('.product-name a')!.getAttribute('href')).toBe(
      '/product/live-probe-spinach',
    );
  });

  describe('the four sidebar blocks that are gone', () => {
    /**
     * architecture.md defers promotion-service — "nothing computes it yet" —
     * and names "coupon codes" as its reversal trigger. Building the form
     * would decide an architectural question from a frontend task.
     */
    it('offers no coupon form', async () => {
      const { dom } = await open();

      expect(dom().textContent?.toLowerCase()).not.toContain('coupon');
      expect(dom().querySelector('input[type="text"]')).toBeNull();
    });

    /** shipping-service is deferred too. */
    it('offers no shipping or tax estimator', async () => {
      const { dom } = await open();

      expect(dom().textContent?.toLowerCase()).not.toContain('estimate shipping');
    });

    /**
     * ONE TOTAL, NOT FOUR. CartResponse has `total` and nothing else — no
     * subtotal, no delivery, no discount. Showing lines that will read zero
     * for ever would invite someone to wonder why.
     */
    it('shows one total rather than a breakdown', async () => {
      const { dom } = await open();

      const summary = dom().querySelector('.cart-total')!.textContent!;
      expect(summary).toContain('Total');
      expect(summary).not.toContain('Subtotal');
      expect(summary).not.toContain('Delivery');
      expect(summary).not.toContain('Discount');
    });
  });

  describe('quantity', () => {
    /** PATCH SETS THE TOTAL. A delta here doubles the basket on every edit. */
    it('patches the resulting total, not a delta', async () => {
      const { harness, dom } = await open();

      dom().querySelector<HTMLButtonElement>('.quantity .btn:last-of-type')!.click();
      await settle(harness);

      const request = http.expectOne(CART.item(VARIANT));
      expect(request.request.method).toBe('PATCH');
      expect(request.request.body).toEqual({ quantity: 3 });
      request.flush(cart({ lines: [line({ quantity: 3 })] }));
    });

    /**
     * ZERO IS NEVER SENT. `@Min(1)` makes it a VALIDATION_FAILED, and the
     * server's reasoning is that "a client that computes its way to zero and
     * finds the line gone is harder to reason about". So the minus button
     * stops, and the `.product-remove` column does removal.
     */
    it('disables the minus button at one and sends nothing', async () => {
      const { harness, dom } = await open(cart({ lines: [line({ quantity: 1 })] }));

      const minus = dom().querySelector<HTMLButtonElement>('.quantity .btn')!;
      expect(minus.disabled).toBe(true);

      minus.click();
      await settle(harness);

      http.expectNone(CART.item(VARIANT));
    });

    /** 999 is the server's own ceiling, probed. */
    it('disables the plus button at the server’s ceiling', async () => {
      const { dom } = await open(cart({ lines: [line({ quantity: 999 })] }));

      const buttons = Array.from(dom().querySelectorAll<HTMLButtonElement>('.quantity .btn'));
      expect(buttons.at(-1)!.disabled).toBe(true);
    });

    it('clamps a typed value to the ceiling rather than being refused', async () => {
      const { harness, dom } = await open();

      const field = dom().querySelector<HTMLInputElement>('.quantity input')!;
      field.value = '5000';
      field.dispatchEvent(new Event('change'));
      await settle(harness);

      const request = http.expectOne(CART.item(VARIANT));
      expect(request.request.body).toEqual({ quantity: 999 });
      request.flush(cart({ lines: [line({ quantity: 999 })] }));
    });

    /**
     * A cleared or nonsense box sends NOTHING. Falling back to 1 would
     * quietly reduce an order of twelve because a box was cleared mid-edit.
     */
    it('sends nothing for a cleared or unparseable box', async () => {
      const { harness, dom } = await open(cart({ lines: [line({ quantity: 12 })] }));

      for (const bad of ['', '0', '-4', 'banana']) {
        const field = dom().querySelector<HTMLInputElement>('.quantity input')!;
        field.value = bad;
        field.dispatchEvent(new Event('change'));
        await settle(harness);

        http.expectNone(CART.item(VARIANT));
      }
    });

    it('sends nothing when the typed value is already the quantity', async () => {
      const { harness, dom } = await open();

      const field = dom().querySelector<HTMLInputElement>('.quantity input')!;
      field.value = '2';
      field.dispatchEvent(new Event('change'));
      await settle(harness);

      http.expectNone(CART.item(VARIANT));
    });
  });

  describe('removal', () => {
    it('deletes the line', async () => {
      const { harness, dom } = await open();

      dom().querySelector<HTMLButtonElement>('.product-remove button')!.click();
      await settle(harness);

      const request = http.expectOne(CART.item(VARIANT));
      expect(request.request.method).toBe('DELETE');
      request.flush(cart({ lines: [] }));
      await settle(harness);

      expect(dom().textContent).toContain('Your cart is empty');
    });

    it('empties the whole cart', async () => {
      const { harness, dom } = await open();

      Array.from(dom().querySelectorAll<HTMLButtonElement>('button'))
        .find((b) => b.textContent?.includes('Empty my cart'))!
        .click();
      await settle(harness);

      const request = http.expectOne((r) => r.url === CART.get && r.method === 'DELETE');
      request.flush(null, { status: 204, statusText: 'No Content' });
      await settle(harness);

      /* The clear returns no body, so the page re-reads. */
      http.expectOne((r) => r.url === CART.get && r.method === 'GET').flush(cart({ lines: [] }));
    });
  });

  describe('the three stock states', () => {
    it('says nothing when every line is in stock', async () => {
      const { dom } = await open();

      expect(dom().querySelector('.alert-warning')).toBeNull();
      expect(dom().querySelector('.alert-secondary')).toBeNull();
    });

    it('warns when a line has fewer in stock than asked for', async () => {
      const { dom } = await open(
        cart({ lines: [line({ quantity: 90, available: 5, sufficient: false })] }),
      );

      expect(dom().querySelector('.alert-warning')?.textContent).toContain('fewer in stock');
      expect(dom().textContent).toContain('Only 5 left in stock');
    });

    /**
     * THE THIRD STATE. `availabilityKnown: false` means inventory could not be
     * reached, and the server returns the cart anyway on purpose — "a cart
     * without stock warnings is complete and correct". Claiming "out of stock"
     * here would invent a fact.
     */
    it('says stock is unknown rather than claiming it is short', async () => {
      const { dom } = await open(
        cart({
          lines: [line({ sufficient: false, available: 0 })],
          availabilityKnown: false,
        }),
      );

      expect(dom().querySelector('.alert-secondary')?.textContent).toContain('could not check');
      expect(dom().textContent).not.toContain('fewer in stock');
      expect(dom().textContent).not.toContain('left in stock');
    });

    /**
     * THE UNKNOWN BRANCH MUST PRECEDE THE SHORT-STOCK ONE, and that ordering
     * is the only thing stopping an unreachable inventory being reported as
     * "out of stock": every line in the cart below IS short, so both branches
     * would otherwise qualify.
     *
     * A break probe taught this. The component used to carry an
     * availabilityKnown guard inside hasStockWarning as well, and removing it
     * failed nothing — the template was already doing the work. Second time
     * this redundancy has appeared; v11.33 records the first.
     */
    it('prefers the unknown-stock notice over the short-stock warning', async () => {
      const { dom } = await open(
        cart({
          lines: [line({ quantity: 90, available: 2, sufficient: false })],
          availabilityKnown: false,
        }),
      );

      expect(dom().querySelector('.alert-secondary')).toBeTruthy();
      expect(dom().querySelector('.alert-warning')).toBeNull();
    });

    it('marks a line the catalogue no longer sells', async () => {
      const { dom } = await open(cart({ lines: [line({ purchasable: false })] }));

      expect(dom().textContent).toContain('No longer available');
    });
  });

  /**
   * A CART THAT IS NOT EMPTY AND SHOWS NOTHING. These ids are in neither
   * `lines` nor `total`, so without handling them a cart holding only archived
   * variants renders as empty while the server still holds rows.
   */
  describe('unknown variants', () => {
    it('reports them rather than rendering an empty cart', async () => {
      const { dom } = await open(cart({ lines: [], unknownVariantIds: [VARIANT, OTHER] }));

      expect(dom().textContent).not.toContain('Your cart is empty');
      expect(dom().querySelector('.alert-warning')?.textContent).toContain('no longer sold');
      expect(dom().querySelector('.alert-warning')?.textContent).toContain('2 items are');
    });

    /**
     * Removed one at a time because there is no bulk endpoint, and
     * SEQUENTIALLY rather than in parallel: each DELETE returns the whole
     * cart, so concurrent calls would race and the last to ARRIVE would win.
     */
    it('removes them one at a time, in order', async () => {
      const { harness, dom } = await open(cart({ lines: [], unknownVariantIds: [VARIANT, OTHER] }));

      Array.from(dom().querySelectorAll<HTMLButtonElement>('button'))
        .find((b) => b.textContent?.includes('Remove'))!
        .click();
      await settle(harness);

      http.expectNone(CART.item(OTHER));
      http.expectOne(CART.item(VARIANT)).flush(cart({ lines: [] }));
      await settle(harness);

      http.expectOne(CART.item(OTHER)).flush(cart({ lines: [] }));
      await settle(harness);

      http.expectOne((r) => r.url === CART.get && r.method === 'GET').flush(cart({ lines: [] }));
    });

    it('treats a cart with neither lines nor unknown ids as empty', async () => {
      const { dom } = await open(cart({ lines: [] }));

      expect(dom().textContent).toContain('Your cart is empty');
      expect(dom().querySelector('a[href="/shop"]')).toBeTruthy();
    });
  });

  describe('failures', () => {
    it('reports the server’s message when the cart will not load', async () => {
      const { dom } = await open('error');

      expect(dom().querySelector('.alert-danger')?.textContent).toContain(
        'The cart is unavailable.',
      );
    });

    /**
     * The server's QUANTITY_LIMIT text names the actual ceiling, which is
     * configurable — restating it here would eventually be wrong.
     */
    it('shows the server’s own ceiling message', async () => {
      const { harness, dom } = await open();

      const field = dom().querySelector<HTMLInputElement>('.quantity input')!;
      field.value = '500';
      field.dispatchEvent(new Event('change'));
      await settle(harness);

      http.expectOne(CART.item(VARIANT)).flush(
        { status: 400, code: 'QUANTITY_LIMIT', message: 'A single line is limited to 999 units.' },
        { status: 400, statusText: 'Bad Request' },
      );
      await settle(harness);

      /*
       * THE PAGE RE-READS AFTER A REFUSED PATCH, and this test drove two
       * component changes.
       *
       * Without the reload the input keeps showing the typed 500 beside the
       * error, because `[value]="line.quantity"` binds an unchanged 2 and so
       * writes nothing to the DOM. The reload also covers the refusal that can
       * really happen here — a 404 for a line removed elsewhere — where the
       * displayed cart is the thing that is wrong.
       *
       * And the reload must NOT raise the full-page loading state: the
       * template's outermost branch is `@if (loading())`, so doing that
       * removed the error banner from the DOM a tick after writing it.
       */
      http.expectOne((r) => r.url === CART.get && r.method === 'GET').flush(cart());
      await settle(harness);

      expect(dom().querySelector('.alert-danger')?.textContent).toContain(
        'A single line is limited to 999 units.',
      );

      /*
       * THE AUTHORITATIVE FIGURES COME FROM THE SERVER, and those are what is
       * asserted. The typed box is NOT reverted — `@for` tracks by variantId,
       * so a reload carrying the same quantity reuses the row and the `[value]`
       * binding writes nothing, leaving the 500 the shopper typed. That is
       * deliberate: the line total and item count below are correct, and a box
       * showing what someone typed beside an error explaining it was not
       * applied beats one that silently reverts their input.
       */
      expect(dom().querySelector('.total')?.textContent).toContain('251');
      expect(dom().querySelector('.cart-total')?.textContent).toContain('2');
    });
  });

  /**
   * A RE-READ MUST NOT BLANK THE PAGE — asserted DURING the in-flight reload,
   * which is the only moment it can be observed. `loading` drives the
   * template's outermost branch, so raising it on a re-read takes the whole
   * body out of the DOM: the cart vanishes and the error banner with it.
   *
   * A break probe found this gap: restoring the unconditional
   * `loading.set(true)` failed nothing, because every other test flushes the
   * reload before asserting and by then loading is false either way.
   */
  it('keeps the cart and the error on screen while re-reading', async () => {
    const { harness, dom } = await open();

    const field = dom().querySelector<HTMLInputElement>('.quantity input')!;
    field.value = '7';
    field.dispatchEvent(new Event('change'));
    await settle(harness);

    http.expectOne(CART.item(VARIANT)).flush(
      { status: 404, code: 'RESOURCE_NOT_FOUND', message: 'Cart line not found.' },
      { status: 404, statusText: 'Not Found' },
    );
    await settle(harness);

    /* The recovery reload is in flight and deliberately unanswered here. */
    expect(dom().textContent).not.toContain('Loading your cart');
    expect(dom().querySelector('.cart-list')).toBeTruthy();
    expect(dom().querySelector('.alert-danger')?.textContent).toContain('Cart line not found.');

    http.expectOne((r) => r.url === CART.get && r.method === 'GET').flush(cart());
  });

  it('sends the shopper on to checkout', async () => {
    const { harness, dom } = await open();
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

    Array.from(dom().querySelectorAll<HTMLButtonElement>('button'))
      .find((b) => b.textContent?.includes('Proceed to checkout'))!
      .click();
    await settle(harness);

    expect(navigate).toHaveBeenCalledWith(['/checkout']);
  });
});
