import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Observable, catchError, map, switchMap, tap, throwError } from 'rxjs';
import { CART } from './api.config';
import { CartResponse } from './cart.types';
import { codeFor } from './api-error';

/**
 * The guest cart token's key in localStorage.
 *
 * localStorage RATHER THAN sessionStorage, matching the refresh token's
 * reasoning (v11.31) rather than the dashboard's: cart-service gives the token
 * a 30-DAY Redis TTL, and a basket that evaporates when a tab closes would
 * throw that away. A guest cart is low-value data by construction — it holds
 * variant ids and quantities, no identity and no money.
 */
const CART_TOKEN_KEY = 'ministore.client.cart';

/** The header cart-service identifies a guest cart by. */
const CART_TOKEN_HEADER = 'X-Cart-Token';

/**
 * The cart — TASK-125 adds to it; TASK-126 builds the page that reads it.
 *
 * ONLY add() AND THE BADGE LIVE HERE FOR NOW. TASK-126's description owns "a
 * shared cart state service driving the header badge", and this is the start
 * of it rather than a parallel implementation that task would have to merge.
 */
@Injectable({ providedIn: 'root' })
export class CartService {
  private readonly http = inject(HttpClient);

  /** Last known cart, for the badge. Null until something reads or writes. */
  private readonly latest = signal<CartResponse | null>(null);

  readonly totalQuantity = computed(() => this.latest()?.totalQuantity ?? 0);
  readonly lineCount = computed(() => this.latest()?.lineCount ?? 0);

  /**
   * Adds a variant, and CAPTURES THE MINTED TOKEN.
   *
   * `observe: 'response'` IS THE WHOLE POINT OF THIS METHOD. cart-service
   * returns a new guest-cart token in the X-Cart-Token RESPONSE HEADER, and
   * ONLY on the request that minted it — its own comment explains why:
   * echoing it every time "would be noise the client must learn to ignore,
   * and would leak a guest's token into logs and proxies far more often than
   * necessary. One response carries it; the client stores it then."
   *
   * ANGULAR'S DEFAULT `observe: 'body'` DISCARDS HEADERS ENTIRELY. So the
   * natural `http.post<CartResponse>(url, body)` drops the token silently, the
   * next add arrives with no token and mints ANOTHER cart, and the basket
   * never accumulates past one line. Nothing throws, nothing logs; the only
   * symptom is a cart that forgets.
   *
   * AND THE HEADER HAS TO BE CORS-EXPOSED, which it was not until this task
   * added it to the gateway. Unexposed, it arrives intact and the browser
   * hides it from JavaScript — so this works under curl and fails only in a
   * browser.
   *
   * QUANTITY IS ADDED, NOT SET. The server's comment: "POST, and not
   * idempotent: the quantity is added, so pressing 'add to cart' twice means
   * two." Verified live — 2 then 3 gives totalQuantity 5.
   *
   * NO TOKEN IS SENT WHEN THERE IS NONE, and none is sent for a signed-in
   * shopper either: their cart is keyed by the authenticated subject, and
   * authInterceptor supplies the bearer token.
   */
  add(variantId: string, quantity: number): Observable<CartResponse> {
    return this.http
      .post<CartResponse>(
        CART.items,
        { variantId, quantity },
        { observe: 'response', headers: this.tokenHeader() },
      )
      .pipe(
        tap((response) => {
          /*
           * ABSENT IS NOT EMPTY. Only the minting response carries the header
           * — verified live: the second add returns none — so a missing value
           * must leave the stored token alone. Clearing it here would discard
           * a working cart on the second add, which is the same bug as never
           * storing it, arrived at from the opposite direction.
           */
          const minted = response.headers.get(CART_TOKEN_HEADER);
          if (minted !== null && minted !== '') {
            localStorage.setItem(CART_TOKEN_KEY, minted);
          }
          if (response.body !== null) {
            this.latest.set(response.body);
          }
        }),
        map((response) => response.body as CartResponse),

        /*
         * QUANTITY_LIMIT ON *ADD* MEANS THE CART WAS ALREADY CHANGED, which is
         * the opposite of what a 400 usually means — verified live: posting
         * 1000 against a cap of 999 returns 400 AND leaves the line at 999,
         * while PATCHing 1000 returns the SAME CODE and leaves the cart
         * untouched at 2.
         *
         * The server's check runs after the increment on purpose: "HINCRBY
         * already applied, so two concurrent adds cannot both slip under the
         * ceiling by each reading the pre-increment value." The clamp is the
         * price of that correctness, not an oversight.
         *
         * So the error must be reported AND the cart re-read, or the badge
         * keeps a figure the server has moved on from. The error is re-thrown
         * either way — the caller still has something to tell the shopper.
         */
        catchError((error: unknown) => {
          if (error instanceof HttpErrorResponse && codeFor(error) === 'QUANTITY_LIMIT') {
            return this.load().pipe(switchMap(() => throwError(() => error)));
          }
          return throwError(() => error);
        }),
      );
  }

  /** Reads the cart, for the badge and for TASK-126's page. */
  load(): Observable<CartResponse> {
    return this.http
      .get<CartResponse>(CART.get, { headers: this.tokenHeader() })
      .pipe(tap((cart) => this.latest.set(cart)));
  }

  /**
   * Sets a line's quantity — TASK-126.
   *
   * PATCH SETS THE TOTAL WHERE POST ADDS, and both DTOs say so in as many
   * words. Getting it backwards doubles a shopper's basket on every edit,
   * which looks like a UI that cannot count rather than like a bug.
   *
   * ZERO IS A 400, NOT A REMOVAL — `@Min(1)`, probed: it comes back as
   * VALIDATION_FAILED with a fieldError rather than QUANTITY_LIMIT. The
   * server's reasoning: "DELETE already removes a line, and a client that
   * computes its way to zero and finds the line gone is harder to reason about
   * than one told the value is invalid." So the page never sends zero.
   */
  updateQuantity(variantId: string, quantity: number): Observable<CartResponse> {
    return this.http
      .patch<CartResponse>(CART.item(variantId), { quantity }, { headers: this.tokenHeader() })
      .pipe(tap((cart) => this.latest.set(cart)));
  }

  remove(variantId: string): Observable<CartResponse> {
    return this.http
      .delete<CartResponse>(CART.item(variantId), { headers: this.tokenHeader() })
      .pipe(tap((cart) => this.latest.set(cart)));
  }

  /**
   * Empties the cart. 204 with no body, unlike the per-line delete — the
   * server's comment: "There is no remaining cart to describe, and returning
   * an empty one would invite a client to treat 'cleared' and 'empty' as
   * different states." So the badge is zeroed locally rather than read back.
   */
  clear(): Observable<void> {
    return this.http
      .delete<void>(CART.get, { headers: this.tokenHeader() })
      .pipe(tap(() => this.latest.set(null)));
  }

  /**
   * Folds a guest cart into the signed-in shopper's — TASK-086's endpoint,
   * which TASK-126 claims because no task owned the call and a basket lost at
   * sign-in is the loudest way "cart changes survive" can fail.
   *
   * THE TOKEN GOES IN THE BODY, NOT THE HEADER, and the DTO explains why: "on
   * every other endpoint that header says 'this is my cart', while here it
   * names a DIFFERENT cart being folded into the authenticated one. Same
   * header, opposite meaning, is how a client ends up merging a cart into
   * itself." So tokenHeader() is deliberately NOT used here.
   *
   * IT TAKES MAX ON A CONFLICT, NOT THE SUM — verified live: a guest line of 3
   * merged into a customer line of 5 gives 5. Deliberately unlike add, whose
   * comment reads "two presses are two intentions, two stored records of one
   * intention are not."
   *
   * THE GUEST TOKEN IS FORGOTTEN WHETHER OR NOT THE MERGE SUCCEEDS, and that
   * is the safe direction. On success it names a cart that has been drained.
   * On a 400 it is malformed — the server validates exactly 43 base64url
   * characters, "keeps an arbitrary string out of a Redis key" — so retrying
   * with it would fail identically for ever. Retrying a merged token is
   * harmless either way: probed, it returns 200 with an empty cart, "a merge
   * of nothing".
   */
  merge(guestToken: string): Observable<CartResponse> {
    return this.http.post<CartResponse>(CART.merge, { guestToken }).pipe(
      tap({
        next: (cart) => {
          this.latest.set(cart);
          this.forgetGuestToken();
        },
        error: () => this.forgetGuestToken(),
      }),
    );
  }

  /**
   * What a page calls after a successful sign-in.
   *
   * Returns the cart either way so a caller need not branch: with no guest
   * token there is nothing to merge and a plain load is the right answer —
   * which also populates the badge, since a signed-in shopper may have a
   * server-side cart from another device.
   *
   * MERGE REQUIRES A SESSION — probed, 401 without one — so this must run
   * AFTER the access token is in place, not alongside the login request.
   */
  mergeAfterSignIn(): Observable<CartResponse> {
    const token = this.guestToken();
    return token === null ? this.load() : this.merge(token);
  }

  /** The stored guest token, or null for a shopper who has added nothing. */
  guestToken(): string | null {
    const stored = localStorage.getItem(CART_TOKEN_KEY);
    return stored === null || stored === '' ? null : stored;
  }

  /**
   * Forgets the guest cart locally: once merged, the token names a cart that
   * is no longer the shopper's.
   */
  forgetGuestToken(): void {
    localStorage.removeItem(CART_TOKEN_KEY);
  }

  private tokenHeader(): Record<string, string> {
    const token = this.guestToken();
    return token === null ? {} : { [CART_TOKEN_HEADER]: token };
  }
}
