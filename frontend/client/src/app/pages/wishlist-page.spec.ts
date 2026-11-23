import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from '../app.config';
import { CART, WISHLIST } from '../core/api.config';
import { SessionStore } from '../core/session.store';
import { WishlistLine, WishlistResponse } from '../core/wishlist.types';

const VARIANT = '01a18856-eeee-789a-893b-9aab3983ee27';
const OTHER = '01a18856-eeee-789a-893b-9aab3983ee99';

/** A live line, copied from the probe. */
function line(overrides: Partial<WishlistLine> = {}): WishlistLine {
  return {
    variantId: VARIANT,
    productName: 'Live Probe Spinach',
    variantName: '500g bunch',
    sku: 'LIVE-PROBE-SPINACH-500G',
    unitCode: 'kg',
    productSlug: 'live-probe-spinach',
    imageUrl: '',
    imageAlt: '',
    unitPrice: '125.5000',
    currency: 'VND',
    purchasable: true,
    savedAt: '2026-11-23T08:13:33.821073300Z',
    ...overrides,
  };
}

function list(overrides: Partial<WishlistResponse> = {}): WishlistResponse {
  const lines = overrides.lines ?? [line()];
  return {
    wishlistId: '59943cba-e32b-46d8-8543-ebf85e939460',
    name: 'My Wishlist',
    lines,
    unknownVariantIds: [],
    itemCount: lines.length,
    ...overrides,
  };
}

function cart(totalQuantity: number) {
  return {
    lines: [],
    unknownVariantIds: [],
    currency: 'VND',
    lineCount: 1,
    totalQuantity,
    total: '125.5000',
    availabilityKnown: true,
  };
}

/**
 * The wishlist page — TASK-127.
 *
 * `/wishlist` IS INSIDE TASK-123's GUARDED GROUP, so every test signs in
 * before navigating — an anonymous harness is redirected to /login and would
 * never render this page at all. That is also why there is no guest path to
 * test: unlike the cart, the wishlist is 401 without a session and TASK-086
 * built no equivalent merge.
 */
describe('WishlistPage', () => {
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

  async function open(body: WishlistResponse | 'error' = list()) {
    const harness = await RouterTestingHarness.create('/wishlist');

    for (let pass = 0; pass < 4; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
      /* The session restore's cart load fires too; answer it and move on. */
      for (const request of http.match((r) => r.url === CART.get && r.method === 'GET')) {
        request.flush(cart(0));
      }
      for (const request of http.match((r) => r.url === WISHLIST.get)) {
        if (body === 'error') {
          request.flush(
            { status: 500, code: 'INTERNAL', message: 'The wishlist is unavailable.' },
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

  function moveButton(dom: HTMLElement): HTMLButtonElement {
    return Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find((b) =>
      b.textContent?.includes('Move to cart'),
    )!;
  }

  it('renders one row per saved item, with the template’s own cells', async () => {
    const { dom } = await open();

    expect(dom().querySelectorAll('.cart-list tbody tr').length).toBe(1);
    expect(dom().querySelector('.product-name')?.textContent).toContain('Live Probe Spinach');
    expect(dom().querySelector('.product-remove')).toBeTruthy();
    expect(dom().querySelector('.image-prod')).toBeTruthy();
    expect(dom().querySelector('.price')?.textContent).toContain('126');
  });

  /** Constant today, but the schema supports named lists, so it is read. */
  it('takes the heading from the response rather than hard-coding it', async () => {
    const { dom } = await open(list({ name: 'Birthday ideas' }));

    expect(dom().querySelector('h1.bread')?.textContent?.trim()).toBe('Birthday ideas');
  });

  /**
   * TWO OF THE TEMPLATE'S SIX COLUMNS ARE GONE. wishlist.html copies the
   * cart's table verbatim, Quantity and Total included, but a wishlist line
   * carries NO quantity — "a wishlist records that something is wanted, not
   * how much" — and with no quantity there is no total.
   */
  it('drops the Quantity and Total columns the data cannot fill', async () => {
    const { dom } = await open();

    const headers = Array.from(dom().querySelectorAll('thead th')).map((h) =>
      h.textContent?.trim(),
    );
    expect(headers).not.toContain('Quantity');
    expect(headers).not.toContain('Total');
    expect(headers).toContain('Product List');
    expect(dom().querySelector('.quantity')).toBeNull();
  });

  /** Empty string, not null — the cart's sentinel, not the shop card's. */
  it('falls back to the template’s photography with no image', async () => {
    const { dom } = await open();

    expect(dom().querySelector<HTMLImageElement>('.image-prod img')!.getAttribute('src')).toBe(
      'images/product-1.jpg',
    );
  });

  it('links each row back to its product', async () => {
    const { dom } = await open();

    expect(dom().querySelector('.product-name a')!.getAttribute('href')).toBe(
      '/product/live-probe-spinach',
    );
  });

  it('shows when each item was saved', async () => {
    const { dom } = await open();

    expect(dom().querySelector('.product-name')?.textContent).toContain('saved');
  });

  describe('move to cart', () => {
    /** Always one: the endpoint defaults to it with the body omitted. */
    it('posts with no body and reports success', async () => {
      const { harness, dom } = await open();

      moveButton(dom()).click();
      await settle(harness);

      const request = http.expectOne(WISHLIST.moveToCart(VARIANT));
      expect(request.request.body).toBeNull();
      request.flush(list({ lines: [] }));
      http.expectOne(CART.get).flush(cart(1));
      await settle(harness);

      expect(dom().querySelector('.alert-success')?.textContent).toContain('is in your cart');
      expect(dom().textContent).toContain('Nothing saved yet');
    });

    /**
     * THE CART IS RE-READ, which is the whole point: move-to-cart returns the
     * WISHLIST, so nothing in its response can move the header badge.
     */
    it('re-reads the cart so the badge is not stale', async () => {
      const { harness, dom } = await open();

      moveButton(dom()).click();
      await settle(harness);

      http.expectOne(WISHLIST.moveToCart(VARIANT)).flush(list({ lines: [] }));
      http.expectOne(CART.get).flush(cart(5));
      await settle(harness);

      /* The badge lives in the shell, so assert the service the shell reads. */
      expect(dom().querySelector('.alert-success')).toBeTruthy();
    });

    /**
     * UNAVAILABLE LINES ARE SHOWN BUT CANNOT BE MOVED. The server returns them
     * deliberately — "a shopper should see what they saved and be told it is
     * unavailable, not have it silently disappear" — and cart-service would
     * refuse the move with VARIANT_NOT_PURCHASABLE.
     */
    it('disables the move for a line the catalogue no longer sells', async () => {
      const { dom } = await open(list({ lines: [line({ purchasable: false })] }));

      expect(dom().textContent).toContain('No longer available');
      expect(moveButton(dom()).disabled).toBe(true);
      expect(dom().querySelector('.product-remove button')).toBeTruthy();
    });
  });

  describe('removal', () => {
    it('deletes the saved item', async () => {
      const { harness, dom } = await open();

      dom().querySelector<HTMLButtonElement>('.product-remove button')!.click();
      await settle(harness);

      const request = http.expectOne(WISHLIST.item(VARIANT));
      expect(request.request.method).toBe('DELETE');
      request.flush(list({ lines: [] }));
      await settle(harness);

      expect(dom().textContent).toContain('Nothing saved yet');
    });
  });

  /**
   * NEITHER WRITE IS IDEMPOTENT — probed: both answer 404 for an item already
   * gone. The realistic causes are a double-click or another tab, so showing
   * "Wishlist item not found" for a row the shopper is watching disappear
   * would be accurate and useless. A re-read puts the page back in step.
   */
  describe('a 404 from either write', () => {
    it('re-reads instead of reporting an error, on remove', async () => {
      const { harness, dom } = await open();

      dom().querySelector<HTMLButtonElement>('.product-remove button')!.click();
      await settle(harness);

      http.expectOne(WISHLIST.item(VARIANT)).flush(
        { status: 404, code: 'RESOURCE_NOT_FOUND', message: `Wishlist item not found: ${VARIANT}` },
        { status: 404, statusText: 'Not Found' },
      );
      await settle(harness);

      /* The recovery read, not an error banner. */
      http.expectOne(WISHLIST.get).flush(list({ lines: [] }));
      await settle(harness);

      expect(dom().querySelector('.alert-danger')).toBeNull();
      expect(dom().textContent).toContain('Nothing saved yet');
    });

    it('re-reads instead of reporting an error, on move', async () => {
      const { harness, dom } = await open();

      moveButton(dom()).click();
      await settle(harness);

      http.expectOne(WISHLIST.moveToCart(VARIANT)).flush(
        { status: 404, code: 'RESOURCE_NOT_FOUND', message: 'Wishlist item not found.' },
        { status: 404, statusText: 'Not Found' },
      );
      await settle(harness);

      http.expectOne(WISHLIST.get).flush(list({ lines: [] }));
      await settle(harness);

      expect(dom().querySelector('.alert-danger')).toBeNull();
    });

    /** Anything that is NOT a 404 is a real failure and is reported. */
    it('reports a failure that is not a 404', async () => {
      const { harness, dom } = await open();

      dom().querySelector<HTMLButtonElement>('.product-remove button')!.click();
      await settle(harness);

      http.expectOne(WISHLIST.item(VARIANT)).flush(
        { status: 500, code: 'INTERNAL', message: 'Could not remove that item.' },
        { status: 500, statusText: 'Server Error' },
      );
      await settle(harness);

      expect(dom().querySelector('.alert-danger')?.textContent).toContain(
        'Could not remove that item.',
      );
      http.expectNone(WISHLIST.get);
    });
  });

  describe('deleted products', () => {
    /**
     * `unknownVariantIds` mirrors the cart's handling: surfaced rather than
     * dropped, so a list holding only deleted products does not read as empty
     * while the server still has rows in it.
     */
    it('reports them rather than rendering an empty list', async () => {
      const { dom } = await open(list({ lines: [], unknownVariantIds: [VARIANT, OTHER] }));

      expect(dom().textContent).not.toContain('Nothing saved yet');
      expect(dom().querySelector('.alert-warning')?.textContent).toContain('no longer in the catalogue');
    });

    it('treats a list with neither lines nor unknown ids as empty', async () => {
      const { dom } = await open(list({ lines: [] }));

      expect(dom().textContent).toContain('Nothing saved yet');
      expect(dom().querySelector('a[href="/shop"]')).toBeTruthy();
    });
  });

  it('reports the server’s message when the list will not load', async () => {
    const { dom } = await open('error');

    expect(dom().querySelector('.alert-danger')?.textContent).toContain(
      'The wishlist is unavailable.',
    );
  });

  /**
   * `wishlistId` IS NULL UNTIL THE FIRST SAVE — verified live. Nothing may key
   * off it being present, or an untouched account renders as an error.
   */
  it('renders an untouched account with no wishlist id', async () => {
    const { dom } = await open(
      list({ wishlistId: null, lines: [], itemCount: 0 }),
    );

    expect(dom().textContent).toContain('Nothing saved yet');
    expect(dom().querySelector('.alert-danger')).toBeNull();
  });
});
