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

  /**
   * THE TWO WRITE ENDPOINTS MEAN OPPOSITE THINGS BY THE SAME WORD - TASK-126,
   * and both DTOs say so explicitly. `POST /items` ADDS a quantity; `PATCH
   * /items/{id}` SETS it. Getting that backwards doubles a shopper's basket on
   * every edit, which reads as a UI that cannot count.
   */
  describe('updateQuantity', () => {
    it('PATCHes the total, not a delta', () => {
      service.updateQuantity(VARIANT, 7).subscribe();

      const request = http.expectOne(CART.item(VARIANT));
      expect(request.request.method).toBe('PATCH');
      expect(request.request.body).toEqual({ quantity: 7 });
      request.flush(cart(7));
    });

    it('sends the guest token with the patch', () => {
      service.add(VARIANT, 1).subscribe();
      http.expectOne(CART.items).flush(cart(1), { headers: { 'X-Cart-Token': 'minted-token-1' } });

      service.updateQuantity(VARIANT, 4).subscribe();
      const request = http.expectOne(CART.item(VARIANT));

      expect(request.request.headers.get('X-Cart-Token')).toBe('minted-token-1');
      request.flush(cart(4));
    });

    it('updates the badge from the response', () => {
      service.updateQuantity(VARIANT, 9).subscribe();
      http.expectOne(CART.item(VARIANT)).flush(cart(9));

      expect(service.totalQuantity()).toBe(9);
    });

    /**
     * A REFUSED PATCH CHANGED NOTHING - probed live: sending 1000 against a
     * cap of 999 returns 400 QUANTITY_LIMIT and leaves the cart at 2. So there
     * is nothing to re-read, and no reload is issued.
     */
    it('does not re-read the cart when a patch is refused', () => {
      service.updateQuantity(VARIANT, 1000).subscribe({ error: () => undefined });

      http.expectOne(CART.item(VARIANT)).flush(
        { status: 400, code: 'QUANTITY_LIMIT', message: 'A single line is limited to 999 units.' },
        { status: 400, statusText: 'Bad Request' },
      );

      http.expectNone(CART.get);
    });
  });

  /**
   * QUANTITY_LIMIT ON *ADD* IS THE OPPOSITE CASE, and this is the test that
   * records it. Probed live: POSTing 1000 returns the SAME error code but the
   * line HAS been clamped to 999 - the server checks after the HINCRBY so that
   * "two concurrent adds cannot both slip under the ceiling". So the error
   * must be reported AND the cart re-read, or the badge keeps a number the
   * server has moved past.
   */
  describe('the add path clamp', () => {
    it('re-reads the cart when an add is capped, and still reports the error', () => {
      let caught: unknown;
      service.add(VARIANT, 1000).subscribe({ error: (e: unknown) => (caught = e) });

      http.expectOne(CART.items).flush(
        { status: 400, code: 'QUANTITY_LIMIT', message: 'A single line is limited to 999 units.' },
        { status: 400, statusText: 'Bad Request' },
      );

      /* The reload the clamp makes necessary. */
      http.expectOne(CART.get).flush(cart(999));

      expect(caught).toBeDefined();
      expect(service.totalQuantity()).toBe(999);
    });

    /** Any other failure changed nothing, so it must not trigger a reload. */
    it('does not re-read for an unrelated failure', () => {
      service.add(VARIANT, 1).subscribe({ error: () => undefined });

      http.expectOne(CART.items).flush(
        { status: 409, code: 'VARIANT_NOT_PURCHASABLE', message: 'That item is no longer available.' },
        { status: 409, statusText: 'Conflict' },
      );

      http.expectNone(CART.get);
    });
  });

  describe('remove and clear', () => {
    it('DELETEs one line and takes the cart back', () => {
      service.remove(VARIANT).subscribe();

      const request = http.expectOne(CART.item(VARIANT));
      expect(request.request.method).toBe('DELETE');
      request.flush(cart(0, 0));

      expect(service.totalQuantity()).toBe(0);
    });

    /**
     * Clearing is 204 with no body, unlike the per-line delete - "there is no
     * remaining cart to describe, and returning an empty one would invite a
     * client to treat 'cleared' and 'empty' as different states." So the badge
     * is zeroed locally rather than read from a response that has none.
     */
    it('zeroes the badge on a clear with no body', () => {
      service.add(VARIANT, 3).subscribe();
      http.expectOne(CART.items).flush(cart(3));
      expect(service.totalQuantity()).toBe(3);

      service.clear().subscribe();
      const request = http.expectOne(CART.get);
      expect(request.request.method).toBe('DELETE');
      request.flush(null, { status: 204, statusText: 'No Content' });

      expect(service.totalQuantity()).toBe(0);
    });
  });

  /**
   * The merge - TASK-086's endpoint, which TASK-126 claims because no task
   * owned the call and a basket lost at sign-in is the loudest way "cart
   * changes survive" can be false.
   */
  describe('merge', () => {
    /**
     * THE TOKEN GOES IN THE BODY, NOT THE HEADER, and the DTO explains why:
     * "on every other endpoint that header says 'this is my cart', while here
     * it names a DIFFERENT cart being folded into the authenticated one. Same
     * header, opposite meaning, is how a client ends up merging a cart into
     * itself."
     */
    it('sends the guest token in the body and not the header', () => {
      service.add(VARIANT, 1).subscribe();
      http.expectOne(CART.items).flush(cart(1), { headers: { 'X-Cart-Token': 'guest-token-43' } });

      service.merge('guest-token-43').subscribe();
      const request = http.expectOne(CART.merge);

      expect(request.request.body).toEqual({ guestToken: 'guest-token-43' });
      expect(request.request.headers.has('X-Cart-Token')).toBe(false);
      request.flush(cart(5));
    });

    /** Once merged the token names a drained cart, so it is dropped. */
    it('forgets the guest token after a successful merge', () => {
      service.add(VARIANT, 1).subscribe();
      http.expectOne(CART.items).flush(cart(1), { headers: { 'X-Cart-Token': 'guest-token-43' } });
      expect(service.guestToken()).toBe('guest-token-43');

      service.merge('guest-token-43').subscribe();
      http.expectOne(CART.merge).flush(cart(5));

      expect(service.guestToken()).toBeNull();
    });

    /**
     * AND FORGETS IT ON FAILURE TOO, which is the safe direction. The server
     * validates exactly 43 base64url characters - probed: a short token is a
     * 400 VALIDATION_FAILED - so a malformed stored value would fail
     * identically for ever. Keeping it would retry a doomed call on every
     * subsequent sign-in.
     */
    it('forgets a token the server rejects', () => {
      service.add(VARIANT, 1).subscribe();
      http.expectOne(CART.items).flush(cart(1), { headers: { 'X-Cart-Token': 'too-short' } });

      service.merge('too-short').subscribe({ error: () => undefined });
      http.expectOne(CART.merge).flush(
        { status: 400, code: 'VALIDATION_FAILED', message: 'One or more fields are invalid.' },
        { status: 400, statusText: 'Bad Request' },
      );

      expect(service.guestToken()).toBeNull();
    });

    it('updates the badge from the merged cart', () => {
      service.merge('guest-token-43').subscribe();
      http.expectOne(CART.merge).flush(cart(5, 2));

      expect(service.totalQuantity()).toBe(5);
      expect(service.lineCount()).toBe(2);
    });
  });

  describe('mergeAfterSignIn', () => {
    it('merges when a guest token exists', () => {
      service.add(VARIANT, 1).subscribe();
      http.expectOne(CART.items).flush(cart(1), { headers: { 'X-Cart-Token': 'guest-token-43' } });

      service.mergeAfterSignIn().subscribe();
      const request = http.expectOne(CART.merge);

      expect(request.request.body).toEqual({ guestToken: 'guest-token-43' });
      request.flush(cart(5));
    });

    /**
     * With no guest token there is nothing to merge, and a plain load is the
     * right answer rather than nothing at all - a signed-in shopper may have a
     * server-side cart from another device, and the badge should show it.
     */
    it('loads instead when there is no guest cart', () => {
      service.mergeAfterSignIn().subscribe();

      http.expectNone(CART.merge);
      http.expectOne(CART.get).flush(cart(4));

      expect(service.totalQuantity()).toBe(4);
    });
  });
});
