import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Observable, map, tap } from 'rxjs';
import { CART } from './api.config';
import { CartResponse } from './cart.types';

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
      );
  }

  /** Reads the cart, for the badge and for TASK-126's page. */
  load(): Observable<CartResponse> {
    return this.http
      .get<CartResponse>(CART.get, { headers: this.tokenHeader() })
      .pipe(tap((cart) => this.latest.set(cart)));
  }

  /** The stored guest token, or null for a shopper who has added nothing. */
  guestToken(): string | null {
    const stored = localStorage.getItem(CART_TOKEN_KEY);
    return stored === null || stored === '' ? null : stored;
  }

  /**
   * Forgets the guest cart locally.
   *
   * TASK-126 or whichever task owns TASK-086's merge call will want this after
   * a successful merge: once the guest cart has been folded into the
   * customer's, the token names a cart that is no longer the shopper's.
   */
  forgetGuestToken(): void {
    localStorage.removeItem(CART_TOKEN_KEY);
  }

  private tokenHeader(): Record<string, string> {
    const token = this.guestToken();
    return token === null ? {} : { [CART_TOKEN_HEADER]: token };
  }
}
