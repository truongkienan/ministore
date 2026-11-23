import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { WISHLIST } from './api.config';

/**
 * Saving a product for later — TASK-125 adds to it; TASK-127 builds the page.
 *
 * IT REQUIRES AUTHENTICATION, UNLIKE THE CART, and that asymmetry is the one
 * thing worth knowing here. Probed through the gateway: POST
 * /api/v1/wishlist/items with no token is **401**, where the same call to the
 * cart succeeds as a guest. cart-service owns both controllers, so this is a
 * deliberate difference rather than an oversight — a wishlist is tied to a
 * person, a basket need not be.
 *
 * THERE IS NO GUEST WISHLIST AND NO MERGE ENDPOINT. TASK-086 built both for
 * carts and nothing equivalent exists here, which is why the product page
 * sends an anonymous shopper to sign in rather than saving locally: a
 * localStorage wishlist would have no server counterpart to sync with.
 *
 * NO QUANTITY. The request carries only a variantId, and the server's comment
 * says why: "A wishlist is a set: the variant is either saved or it is not,
 * and saving it twice is the same assertion." So a duplicate save is a no-op
 * rather than an error (v8.6).
 */
@Injectable({ providedIn: 'root' })
export class WishlistService {
  private readonly http = inject(HttpClient);

  /**
   * Saves a variant. The bearer token comes from authInterceptor; this must
   * only be called for a signed-in shopper, or it 401s — which the refresh
   * interceptor would then try to repair, fail, and redirect from.
   */
  add(variantId: string): Observable<unknown> {
    return this.http.post(WISHLIST.items, { variantId });
  }
}
