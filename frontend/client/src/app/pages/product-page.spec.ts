import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { HttpTestingController, TestRequest, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from '../app.config';
import { CART, SHOP, WISHLIST } from '../core/api.config';
import { SessionStore } from '../core/session.store';
import { ProductVariant, ShopProduct } from '../core/shop.types';

const SMALL: ProductVariant = {
  id: 'v-500g',
  sku: 'LIVE-PROBE-SPINACH-500G',
  name: '500g bunch',
  price: 125.5,
  currency: 'VND',
  compareAtPrice: null,
  attributes: {},
  isDefault: true,
};

const LARGE: ProductVariant = {
  id: 'v-1kg',
  sku: 'LIVE-PROBE-SPINACH-1KG',
  name: '1kg bag',
  price: 230,
  currency: 'VND',
  compareAtPrice: 260,
  attributes: {},
  isDefault: false,
};

/** The live response, with variants and images varied per test. */
function product(overrides: Partial<ShopProduct> = {}): ShopProduct {
  return {
    id: '01a18856-eee7-74ef-bfcf-893d8e3af013',
    name: 'Live Probe Spinach',
    slug: 'live-probe-spinach',
    description: 'TASK-091 live run',
    unitCode: 'kg',
    averageRating: 0,
    reviewCount: 0,
    variants: [SMALL],
    images: [],
    categories: [],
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
    total: '251.0000',
    availabilityKnown: true,
  };
}

/**
 * The product detail page — TASK-125.
 *
 * TIMING, per v11.33: tick() flushes the effect that SCHEDULES a resource's
 * request; awaiting stability before the flush deadlocks, because an
 * unanswered request is itself a pending task. So this drains, ticks and
 * flushes in a loop rather than awaiting anything directly.
 */
describe('ProductPage', () => {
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

  async function open(body: ShopProduct | 'missing' = product(), slug = 'live-probe-spinach') {
    const harness = await RouterTestingHarness.create(`/product/${slug}`);

    for (let pass = 0; pass < 4; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
      for (const request of http.match((r) => r.url === SHOP.product(slug))) {
        if (body === 'missing') {
          request.flush(
            { status: 404, code: 'RESOURCE_NOT_FOUND', message: `Product not found: ${slug}` },
            { status: 404, statusText: 'Not Found' },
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

  function button(dom: HTMLElement, label: string): HTMLButtonElement {
    return Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find((b) =>
      b.textContent?.includes(label),
    )!;
  }

  it('renders the live product', async () => {
    const { dom } = await open();

    expect(dom().querySelector('h3')?.textContent?.trim()).toBe('Live Probe Spinach');
    expect(dom().textContent).toContain('TASK-091 live run');
    expect(dom().textContent).toContain('per kg');
  });

  /**
   * 404 COVERS BOTH "no such product" AND "not published yet" — v11.21 records
   * the unpublished case deliberately taking the same path, because a 403
   * would confirm it exists. So the wording must claim neither.
   */
  it('explains a 404 without claiming which cause it was', async () => {
    const { dom } = await open('missing');

    expect(dom().textContent).toContain('isn’t available');
    expect(dom().textContent?.toLowerCase()).not.toContain('unpublished');
    expect(dom().textContent?.toLowerCase()).not.toContain('does not exist');
    expect(dom().querySelector('a[href="/shop"]')).toBeTruthy();
  });

  it('shows no review figures when there are none', async () => {
    const { dom } = await open();

    expect(dom().textContent).toContain('No reviews yet');
    expect(dom().querySelector('.rate')?.textContent).not.toContain('0 / 5');
  });

  describe('variant selection', () => {
    /** A single variant needs no picker, and a select of one reads as broken. */
    it('shows no select for a single variant', async () => {
      const { dom } = await open();

      expect(dom().querySelector('#variant')).toBeNull();
      expect(dom().textContent).toContain('500g bunch');
    });

    it('offers a select when there is more than one', async () => {
      const { dom } = await open(product({ variants: [SMALL, LARGE] }));

      const options = Array.from(dom().querySelectorAll<HTMLOptionElement>('#variant option'));
      expect(options.map((o) => o.textContent?.trim())).toEqual(['500g bunch', '1kg bag']);
    });

    /**
     * THE DEFAULT IS DERIVED, NOT SET. The resource arrives after the
     * component, so there is no moment at which to assign it imperatively
     * without an effect — deriving means the selection is valid as soon as
     * the data is.
     */
    it('preselects the default variant rather than the first', async () => {
      const { dom } = await open(product({ variants: [LARGE, SMALL] }));

      expect(dom().querySelector<HTMLSelectElement>('#variant')!.value).toBe('v-500g');
    });

    /** Price and currency are PER VARIANT, so the price follows the choice. */
    it('changes the price with the selection', async () => {
      const { harness, dom } = await open(product({ variants: [SMALL, LARGE] }));
      expect(dom().querySelector('.price-sale')!.textContent).toContain('126');
      expect(dom().querySelector('.price-dc')).toBeNull();

      const select = dom().querySelector<HTMLSelectElement>('#variant')!;
      select.value = 'v-1kg';
      select.dispatchEvent(new Event('change'));
      await settle(harness);

      expect(dom().querySelector('.price-sale')!.textContent).toContain('230');
      expect(dom().querySelector('.price-dc')!.textContent).toContain('260');
    });

    /**
     * Both actions take a variantId declared @NotNull, so a product with no
     * variants must disable them rather than send null.
     */
    it('offers no actions for a product with no variants', async () => {
      const { dom } = await open(product({ variants: [] }));

      expect(dom().textContent).toContain('no purchasable options');
      expect(button(dom(), 'Add to cart')).toBeUndefined();
    });
  });

  describe('the gallery', () => {
    /**
     * ImageResponse.variantId IS NULLABLE: an image belongs to one variant or
     * to the product as a whole. Showing all of them would display the 1kg
     * photograph while 500g is selected.
     */
    it('shows the selected variant’s images and the product-level ones', async () => {
      const { dom } = await open(
        product({
          variants: [SMALL, LARGE],
          images: [
            { id: 'i1', variantId: null, url: '/media/shared.jpg', altText: 'Shared', displayOrder: 0, isPrimary: true },
            { id: 'i2', variantId: 'v-500g', url: '/media/small.jpg', altText: 'Small', displayOrder: 1, isPrimary: false },
            { id: 'i3', variantId: 'v-1kg', url: '/media/large.jpg', altText: 'Large', displayOrder: 2, isPrimary: false },
          ],
        }),
      );

      const sources = Array.from(dom().querySelectorAll<HTMLImageElement>('img')).map((i) =>
        i.getAttribute('src'),
      );
      expect(sources).toContain('/media/shared.jpg');
      expect(sources).toContain('/media/small.jpg');
      expect(sources).not.toContain('/media/large.jpg');
    });

    /** Empty is the NORMAL case: the one published product has no images. */
    it('falls back to the template’s photography with no images', async () => {
      const { dom } = await open();

      expect(dom().querySelector<HTMLImageElement>('img')!.getAttribute('src')).toBe(
        'images/product-1.jpg',
      );
    });

    it('prefers the primary image for the hero', async () => {
      const { dom } = await open(
        product({
          images: [
            { id: 'i1', variantId: null, url: '/media/second.jpg', altText: '', displayOrder: 0, isPrimary: false },
            { id: 'i2', variantId: null, url: '/media/primary.jpg', altText: '', displayOrder: 1, isPrimary: true },
          ],
        }),
      );

      expect(dom().querySelector<HTMLImageElement>('img')!.getAttribute('src')).toBe(
        '/media/primary.jpg',
      );
    });
  });

  describe('the quantity control', () => {
    /** jQuery drove these in main.js; Q-010 dropped it. */
    it('starts at one and steps', async () => {
      const { harness, dom } = await open();
      const field = () => dom().querySelector<HTMLInputElement>('#quantity')!;

      expect(field().value).toBe('1');

      button(dom(), '').click();
      dom().querySelector<HTMLButtonElement>('.quantity-right-plus')!.click();
      await settle(harness);

      expect(field().value).toBe('2');
    });

    it('never goes below one', async () => {
      const { harness, dom } = await open();

      expect(dom().querySelector<HTMLButtonElement>('.quantity-left-minus')!.disabled).toBe(true);

      dom().querySelector<HTMLButtonElement>('.quantity-right-plus')!.click();
      await settle(harness);
      dom().querySelector<HTMLButtonElement>('.quantity-left-minus')!.click();
      dom().querySelector<HTMLButtonElement>('.quantity-left-minus')!.click();
      await settle(harness);

      expect(dom().querySelector<HTMLInputElement>('#quantity')!.value).toBe('1');
    });

    /**
     * The field is typeable, so nonsense must never reach the server.
     *
     * ASSERTED ON WHAT IS SENT, NOT ON THE RENDERED BOX, and the first version
     * of this test got that wrong. The input is `type="number"`, so a browser
     * REJECTS "banana" by setting `value` to the empty string — the box then
     * reads '' while the component has correctly clamped to 1, and asserting
     * the DOM failed on behaviour that is the browser's rather than ours. What
     * matters is the quantity that leaves.
     */
    it('never sends a quantity below one, whatever is typed', async () => {
      const { harness, dom } = await open();

      for (const bad of ['banana', '0', '-3', '']) {
        const field = dom().querySelector<HTMLInputElement>('#quantity')!;
        field.value = bad;
        field.dispatchEvent(new Event('change'));
        await settle(harness);

        button(dom(), 'Add to cart').click();
        await settle(harness);

        const request = http.expectOne(CART.items);
        expect(request.request.body, `typing "${bad}" sent a bad quantity`).toEqual({
          variantId: 'v-500g',
          quantity: 1,
        });
        request.flush(cart(1));
        await settle(harness);
      }
    });
  });

  describe('add to cart', () => {
    /** It works for a GUEST — cart-service is permitAll by design. */
    it('posts the selected variant and the chosen quantity', async () => {
      const { harness, dom } = await open();

      dom().querySelector<HTMLButtonElement>('.quantity-right-plus')!.click();
      await settle(harness);
      button(dom(), 'Add to cart').click();
      await settle(harness);

      const request = http.expectOne(CART.items);
      expect(request.request.body).toEqual({ variantId: 'v-500g', quantity: 2 });
      request.flush(cart(2), { headers: { 'X-Cart-Token': 'minted-1' } });
      await settle(harness);

      expect(dom().querySelector('.alert-success')?.textContent).toContain('Added to your cart');
    });

    it('posts the variant the shopper chose, not the default', async () => {
      const { harness, dom } = await open(product({ variants: [SMALL, LARGE] }));

      const select = dom().querySelector<HTMLSelectElement>('#variant')!;
      select.value = 'v-1kg';
      select.dispatchEvent(new Event('change'));
      await settle(harness);

      button(dom(), 'Add to cart').click();
      await settle(harness);

      const request = http.expectOne(CART.items);
      expect(request.request.body).toEqual({ variantId: 'v-1kg', quantity: 1 });
      request.flush(cart(1));
    });

    it('reports the server’s message when the add fails', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Add to cart').click();
      await settle(harness);

      http.expectOne(CART.items).flush(
        { status: 409, code: 'NOT_PURCHASABLE', message: 'That option is not available.' },
        { status: 409, statusText: 'Conflict' },
      );
      await settle(harness);

      expect(dom().querySelector('.alert-danger')?.textContent).toContain(
        'That option is not available.',
      );
      expect(dom().querySelector('.alert-success')).toBeNull();
    });

    it('re-enables the button after a failure', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Add to cart').click();
      await settle(harness);
      http.expectOne(CART.items).flush(null, { status: 500, statusText: 'Server Error' });
      await settle(harness);

      expect(button(dom(), 'Add to cart').disabled).toBe(false);
    });
  });

  describe('add to wishlist', () => {
    /**
     * THE ASYMMETRY THIS PAGE EXISTS TO HANDLE. Saving is 401 without a
     * session — probed — where adding to the cart is not, and there is no
     * guest wishlist or merge endpoint to fall back on.
     */
    it('sends an anonymous shopper to sign in, and back again', async () => {
      const { harness, dom } = await open();
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      expect(button(dom(), 'Sign in to save')).toBeTruthy();
      button(dom(), 'Sign in to save').click();
      await settle(harness);

      expect(navigate).toHaveBeenCalledWith(
        ['/login'],
        { queryParams: { returnUrl: '/product/live-probe-spinach' } },
      );
      /* No request at all: the 401 is anticipated rather than provoked. */
      http.expectNone(WISHLIST.items);
    });

    it('saves for a signed-in shopper', async () => {
      TestBed.inject(SessionStore).setAccessToken('a-live-token', 900);
      const { harness, dom } = await open();

      expect(button(dom(), 'Save')).toBeTruthy();
      button(dom(), 'Save').click();
      await settle(harness);

      const request = http.expectOne(WISHLIST.items);
      expect(request.request.body).toEqual({ variantId: 'v-500g' });
      request.flush(null);
      await settle(harness);

      expect(dom().querySelector('.alert-success')?.textContent).toContain('Saved to your wishlist');
    });

    /** A duplicate save is a server-side no-op (v8.6), so "saved" stays true. */
    it('says saved even for a variant already on the list', async () => {
      TestBed.inject(SessionStore).setAccessToken('a-live-token', 900);
      const { harness, dom } = await open();

      button(dom(), 'Save').click();
      await settle(harness);
      http.expectOne(WISHLIST.items).flush(null);
      await settle(harness);

      button(dom(), 'Save').click();
      await settle(harness);
      http.expectOne(WISHLIST.items).flush(null);
      await settle(harness);

      expect(dom().querySelector('.alert-success')?.textContent).toContain('Saved to your wishlist');
    });

    /** The label tells the shopper which of the two it will be. */
    it('labels the button for the signed-out case', async () => {
      const { dom } = await open();

      expect(dom().textContent).toContain('Sign in to save');
      expect(button(dom(), 'Add to cart')).toBeTruthy();
    });
  });
});
