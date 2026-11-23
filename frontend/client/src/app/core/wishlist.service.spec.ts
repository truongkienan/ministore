import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { WishlistService } from './wishlist.service';
import { CartService } from './cart.service';
import { CART, WISHLIST } from './api.config';
import { WishlistResponse } from './wishlist.types';

const VARIANT = '01a18856-eeee-789a-893b-9aab3983ee27';

/** A live response, copied from the probe. */
function list(itemCount = 1): WishlistResponse {
  return {
    wishlistId: '59943cba-e32b-46d8-8543-ebf85e939460',
    name: 'My Wishlist',
    lines:
      itemCount === 0
        ? []
        : [
            {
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
            },
          ],
    unknownVariantIds: [],
    itemCount,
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

describe('WishlistService', () => {
  let service: WishlistService;
  let http: HttpTestingController;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(WishlistService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    localStorage.clear();
  });

  it('reads the list', () => {
    let received: WishlistResponse | undefined;
    service.load().subscribe((value) => (received = value));

    const request = http.expectOne(WISHLIST.get);
    expect(request.request.method).toBe('GET');
    request.flush(list());

    expect(received?.name).toBe('My Wishlist');
    expect(received?.itemCount).toBe(1);
  });

  /** A wishlist is a set: the request carries no quantity at all. */
  it('saves a variant with no quantity', () => {
    service.add(VARIANT).subscribe();

    const request = http.expectOne(WISHLIST.items);
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({ variantId: VARIANT });
    request.flush(list());
  });

  it('removes a variant', () => {
    service.remove(VARIANT).subscribe();

    const request = http.expectOne(WISHLIST.item(VARIANT));
    expect(request.request.method).toBe('DELETE');
    request.flush(list(0));
  });

  /**
   * THE BEHAVIOUR THIS SERVICE EXISTS TO ABSORB — TASK-127's central finding.
   *
   * move-to-cart returns the WISHLIST, not the cart: "The item left this
   * collection; a client showing the wishlist page wants to see it gone, and
   * can fetch the cart separately if it needs the new totals." Verified live —
   * the cart gained the item while the response described only the emptied
   * list. So nothing in that response can move the header badge, and without a
   * second read the badge is stale on every move.
   */
  describe('moveToCart', () => {
    it('posts with no body, so the server moves one', () => {
      service.moveToCart(VARIANT).subscribe();

      const request = http.expectOne(WISHLIST.moveToCart(VARIANT));
      expect(request.request.method).toBe('POST');
      expect(request.request.body).toBeNull();
      request.flush(list(0));

      http.expectOne(CART.get).flush(cart(1));
    });

    /** THE ASSERTION THAT MATTERS: the badge moves. */
    it('re-reads the cart so the badge is not stale', () => {
      const carts = TestBed.inject(CartService);
      expect(carts.totalQuantity()).toBe(0);

      service.moveToCart(VARIANT).subscribe();
      http.expectOne(WISHLIST.moveToCart(VARIANT)).flush(list(0));
      http.expectOne(CART.get).flush(cart(3));

      expect(carts.totalQuantity()).toBe(3);
    });

    it('still delivers the emptied wishlist to the caller', () => {
      let received: WishlistResponse | undefined;
      service.moveToCart(VARIANT).subscribe((value) => (received = value));

      http.expectOne(WISHLIST.moveToCart(VARIANT)).flush(list(0));
      http.expectOne(CART.get).flush(cart(1));

      expect(received?.itemCount).toBe(0);
    });

    /**
     * The move succeeded; a badge that lags is not worth reporting as a failed
     * move, so the reload's failure is swallowed and the caller still gets its
     * list.
     */
    it('succeeds even when the cart re-read fails', () => {
      let received: WishlistResponse | undefined;
      let failed = false;
      service.moveToCart(VARIANT).subscribe({
        next: (value) => (received = value),
        error: () => (failed = true),
      });

      http.expectOne(WISHLIST.moveToCart(VARIANT)).flush(list(0));
      http.expectOne(CART.get).error(new ProgressEvent('network error'));

      expect(failed).toBe(false);
      expect(received?.itemCount).toBe(0);
    });

    /**
     * A FAILED MOVE MUST NOT TOUCH THE CART. The item never left the list, so
     * re-reading would be a wasted call — and the 404 has to reach the page,
     * which re-reads the wishlist on it.
     */
    it('does not touch the cart when the move itself fails', () => {
      let caught: unknown;
      service.moveToCart(VARIANT).subscribe({ error: (e: unknown) => (caught = e) });

      http.expectOne(WISHLIST.moveToCart(VARIANT)).flush(
        { status: 404, code: 'RESOURCE_NOT_FOUND', message: `Wishlist item not found: ${VARIANT}` },
        { status: 404, statusText: 'Not Found' },
      );

      http.expectNone(CART.get);
      expect(caught).toBeDefined();
    });
  });

  /** The gateway, never cart-service's 8097 directly. */
  it('addresses the gateway rather than the service port', () => {
    for (const url of [WISHLIST.get, WISHLIST.items, WISHLIST.item(VARIANT), WISHLIST.moveToCart(VARIANT)]) {
      expect(url).not.toContain('8097');
      expect(url).toContain('/api/v1/wishlist');
    }
  });
});
