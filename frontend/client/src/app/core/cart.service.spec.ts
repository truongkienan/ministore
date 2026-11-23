import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { CartService } from './cart.service';
import { CART } from './api.config';
import { CartResponse } from './cart.types';

/** A live response, trimmed to the fields under test. */
function cart(totalQuantity: number, lineCount = 1): CartResponse {
  return {
    lines: [],
    unknownVariantIds: [],
    currency: 'VND',
    lineCount,
    totalQuantity,
    total: '251.0000',
    availabilityKnown: true,
  };
}

const VARIANT = '01a18856-eeee-789a-893b-9aab3983ee27';

/**
 * The guest cart token — TASK-125, and the most consequential test here.
 *
 * cart-service returns a minted token in the X-Cart-Token RESPONSE HEADER and
 * ONLY on the request that minted it. Angular's default `observe: 'body'`
 * discards headers entirely, so the natural implementation drops the token
 * silently and every add mints a new cart: the basket never accumulates past
 * one line, and nothing throws or logs.
 *
 * Every behaviour asserted here was verified live through the gateway first.
 */
describe('CartService', () => {
  let service: CartService;
  let http: HttpTestingController;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(CartService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    localStorage.clear();
  });

  describe('the minted token', () => {
    /** THE ONE THAT MATTERS: it is read from a header, not from a body. */
    it('captures the token from the response header', () => {
      service.add(VARIANT, 2).subscribe();

      const request = http.expectOne(CART.items);
      expect(request.request.headers.has('X-Cart-Token')).toBe(false);
      request.flush(cart(2), { headers: { 'X-Cart-Token': 'minted-token-1' } });

      expect(service.guestToken()).toBe('minted-token-1');
    });

    it('sends the stored token on the next add', () => {
      service.add(VARIANT, 2).subscribe();
      http.expectOne(CART.items).flush(cart(2), { headers: { 'X-Cart-Token': 'minted-token-1' } });

      service.add(VARIANT, 3).subscribe();
      const second = http.expectOne(CART.items);

      expect(second.request.headers.get('X-Cart-Token')).toBe('minted-token-1');
      second.flush(cart(5));
    });

    /**
     * ABSENT IS NOT EMPTY, AND THIS IS THE OPPOSITE BUG TO NEVER STORING IT.
     * Verified live: the second add returns NO header, because the server
     * sends it only on the minting request. Clearing the stored token here
     * would discard a working cart on the second add.
     */
    it('keeps the stored token when a later response omits the header', () => {
      service.add(VARIANT, 2).subscribe();
      http.expectOne(CART.items).flush(cart(2), { headers: { 'X-Cart-Token': 'minted-token-1' } });

      service.add(VARIANT, 1).subscribe();
      http.expectOne(CART.items).flush(cart(3));

      expect(service.guestToken()).toBe('minted-token-1');
    });

    /** An empty header value is as good as absent, and must not overwrite. */
    it('ignores an empty token header', () => {
      service.add(VARIANT, 2).subscribe();
      http.expectOne(CART.items).flush(cart(2), { headers: { 'X-Cart-Token': 'minted-token-1' } });

      service.add(VARIANT, 1).subscribe();
      http.expectOne(CART.items).flush(cart(3), { headers: { 'X-Cart-Token': '' } });

      expect(service.guestToken()).toBe('minted-token-1');
    });

    it('reports no token before anything has been added', () => {
      expect(service.guestToken()).toBeNull();
    });

    /** localStorage, so a 30-day Redis TTL is not thrown away by a closed tab. */
    it('persists the token where it survives a tab close', () => {
      service.add(VARIANT, 1).subscribe();
      http.expectOne(CART.items).flush(cart(1), { headers: { 'X-Cart-Token': 'minted-token-1' } });

      expect(localStorage.getItem('ministore.client.cart')).toBe('minted-token-1');
      expect(sessionStorage.length).toBe(0);
    });

    it('forgets the token on request, for TASK-086’s merge', () => {
      service.add(VARIANT, 1).subscribe();
      http.expectOne(CART.items).flush(cart(1), { headers: { 'X-Cart-Token': 'minted-token-1' } });

      service.forgetGuestToken();

      expect(service.guestToken()).toBeNull();
    });
  });

  describe('add', () => {
    /**
     * QUANTITY IS THE AMOUNT TO ADD, NOT THE RESULTING TOTAL. The server's
     * comment: "POST, and not idempotent: the quantity is added, so pressing
     * 'add to cart' twice means two." Verified live — 2 then 3 gives 5.
     */
    it('posts the quantity to add', () => {
      service.add(VARIANT, 3).subscribe();

      const request = http.expectOne(CART.items);
      expect(request.request.method).toBe('POST');
      expect(request.request.body).toEqual({ variantId: VARIANT, quantity: 3 });
      request.flush(cart(3));
    });

    it('delivers the cart body to the caller', () => {
      let received: CartResponse | undefined;
      service.add(VARIANT, 2).subscribe((value) => (received = value));

      http.expectOne(CART.items).flush(cart(2));

      expect(received?.totalQuantity).toBe(2);
    });

    /** The badge reads this, so it must move without anyone re-reading. */
    it('updates the badge counts', () => {
      expect(service.totalQuantity()).toBe(0);

      service.add(VARIANT, 4).subscribe();
      http.expectOne(CART.items).flush(cart(4, 2));

      expect(service.totalQuantity()).toBe(4);
      expect(service.lineCount()).toBe(2);
    });

    it('leaves the badge alone when the add fails', () => {
      service.add(VARIANT, 2).subscribe({ error: () => undefined });
      http.expectOne(CART.items).flush(null, { status: 409, statusText: 'Conflict' });

      expect(service.totalQuantity()).toBe(0);
    });

    /** The gateway, never cart-service's 8097 directly. */
    it('addresses the gateway rather than the service port', () => {
      expect(CART.items).not.toContain('8097');
      expect(CART.get).not.toContain('8097');
    });
  });

  describe('load', () => {
    it('sends the stored token and updates the badge', () => {
      service.add(VARIANT, 2).subscribe();
      http.expectOne(CART.items).flush(cart(2), { headers: { 'X-Cart-Token': 'minted-token-1' } });

      service.load().subscribe();
      const request = http.expectOne(CART.get);

      expect(request.request.headers.get('X-Cart-Token')).toBe('minted-token-1');
      request.flush(cart(6, 1));

      expect(service.totalQuantity()).toBe(6);
    });

    /**
     * A GUEST WITH NO TOKEN SENDS NONE, and the server's comment explains why
     * that matters: "A guest with no token gets an empty cart and NO token.
     * Minting on a read would hand one to every crawler, each creating a Redis
     * key that then sits for its full 30-day TTL."
     */
    it('sends no token header when there is none', () => {
      service.load().subscribe();

      const request = http.expectOne(CART.get);
      expect(request.request.headers.has('X-Cart-Token')).toBe(false);
      request.flush(cart(0, 0));
    });
  });
});
