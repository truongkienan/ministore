import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, of, switchMap } from 'rxjs';
import { WISHLIST } from './api.config';
import { WishlistResponse } from './wishlist.types';
import { CartService } from './cart.service';

/**
 * Saving a product for later — TASK-125 added `add`, TASK-127 the rest.
 *
 * IT REQUIRES AUTHENTICATION THROUGHOUT, UNLIKE THE CART. Probed: a POST with
 * no token is 401, where the same call to the cart succeeds as a guest.
 * cart-service owns both controllers, so this is a deliberate difference — a
 * wishlist is tied to a person, a basket need not be. `/wishlist` is
 * consequently inside TASK-123's guarded route group, and there is no guest
 * list and no merge endpoint as TASK-086 built for carts.
 *
 * NO QUANTITY ON A SAVE. The request carries only a variantId: "a wishlist is
 * a set: the variant is either saved or it is not, and saving it twice is the
 * same assertion." Verified live — a duplicate save returns 200 and leaves
 * `itemCount` at 1.
 */
@Injectable({ providedIn: 'root' })
export class WishlistService {
  private readonly http = inject(HttpClient);
  private readonly cart = inject(CartService);

  /**
   * Saves a variant. The bearer token comes from authInterceptor; this must
   * only be called for a signed-in shopper, or it 401s — which the refresh
   * interceptor would then try to repair, fail, and redirect from.
   */
  add(variantId: string): Observable<unknown> {
    return this.http.post(WISHLIST.items, { variantId });
  }

  load(): Observable<WishlistResponse> {
    return this.http.get<WishlistResponse>(WISHLIST.get);
  }

  /**
   * Removes a saved variant.
   *
   * NOT IDEMPOTENT — probed: deleting something already gone is a **404**, not
   * a quiet success. So a double-click, or a list that has gone stale in
   * another tab, produces an error about an item the shopper can already see
   * is absent. The page treats that 404 as "the list moved on" and re-reads
   * rather than alarming.
   */
  remove(variantId: string): Observable<WishlistResponse> {
    return this.http.delete<WishlistResponse>(WISHLIST.item(variantId));
  }

  /**
   * Moves a saved variant into the cart.
   *
   * THE BODY IS OMITTED TO MOVE ONE, which is the endpoint's own design: "a
   * bare POST moves one, which is the common case. A client wanting more sends
   * `{"quantity": 3}` rather than every caller having to send a body to say
   * 'one'." Verified live both ways — bare gives 1, `{"quantity":4}` gives 4.
   *
   * IT RETURNS THE WISHLIST, NOT THE CART, and that is the trap this method
   * exists to absorb. The server is explicit: "The item left this collection;
   * a client showing the wishlist page wants to see it gone, and can fetch the
   * cart separately if it needs the new totals." So nothing in that response
   * can move the header badge — verified live, the cart gained the item while
   * the response described only the emptied list.
   *
   * SO THE CART IS RE-READ HERE rather than in the page. Leaving it to the
   * caller is how the badge ends up stale: it would work on the wishlist page
   * and silently not on any later one that moves an item.
   *
   * The reload's own failure is swallowed — the move succeeded, and a badge
   * that lags is not worth reporting as a failed move. A 404 (the item was
   * already gone) is left to propagate, because the page re-reads on it.
   */
  moveToCart(variantId: string): Observable<WishlistResponse> {
    return this.http.post<WishlistResponse>(WISHLIST.moveToCart(variantId), null).pipe(
      switchMap((wishlist) =>
        /*
         * The cart reload's failure is swallowed and the wishlist is returned
         * regardless: the move succeeded, and a badge that lags by one page
         * view is not worth reporting as a failed move. A failure of the MOVE
         * itself still propagates — the page re-reads on a 404.
         */
        this.cart.load().pipe(
          catchError(() => of(null)),
          switchMap(() => of(wishlist)),
        ),
      ),
    );
  }
}
