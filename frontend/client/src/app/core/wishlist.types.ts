/**
 * cart-service's wishlist shapes — TASK-127, copied from live responses.
 */

/**
 * One saved variant, enriched from catalog.
 *
 * NO QUANTITY, and the server says why: "a wishlist records that something is
 * wanted, not how much. The quantity is chosen when it moves to the cart,
 * where 1 is the default." So the template's Quantity and Total columns have
 * nothing to put in them.
 *
 * MONEY IS A DECIMAL STRING at scale 4, as in the cart, "because a JSON number
 * is a double in most clients and a double cannot represent money exactly".
 * `currency` is PER LINE here rather than per list, so two saved items may
 * legitimately differ.
 *
 * `imageUrl` IS AN EMPTY STRING when absent — the cart's sentinel, not the
 * shop card's null. Verified in a live response.
 *
 * `purchasable: false` MEANS THE PRODUCT WAS ARCHIVED AFTER IT WAS SAVED, and
 * the line is still returned on purpose: "a shopper should see what they saved
 * and be told it is unavailable, not have it silently disappear."
 */
export interface WishlistLine {
  readonly variantId: string;
  readonly productName: string;
  readonly variantName: string;
  readonly sku: string;
  readonly unitCode: string;
  readonly productSlug: string;
  readonly imageUrl: string;
  readonly imageAlt: string;
  readonly unitPrice: string;
  readonly currency: string;
  readonly purchasable: boolean;
  /** ISO instant, for ordering newest-first. */
  readonly savedAt: string;
}

/**
 * The whole list.
 *
 * `wishlistId` IS NULL UNTIL SOMETHING IS SAVED — verified live: an untouched
 * account returns `{"wishlistId":null,"name":"My Wishlist","lines":[],…}`. So
 * the list is created lazily by the first save, and nothing may key off the id
 * being present.
 *
 * `name` IS CONSTANT TODAY — TASK-087 exposes one implicit "My Wishlist" per
 * customer — but is carried "because the schema supports named lists and a
 * client that reads it will not need changing when they arrive". So the page
 * renders it rather than hard-coding a heading.
 *
 * `unknownVariantIds` mirrors the cart's handling for the same reason: a saved
 * variant whose product was deleted outright is surfaced rather than dropped,
 * "so the client can offer to remove it instead of the entry vanishing
 * unexplained".
 */
export interface WishlistResponse {
  readonly wishlistId: string | null;
  readonly name: string;
  readonly lines: readonly WishlistLine[];
  readonly unknownVariantIds: readonly string[];
  readonly itemCount: number;
}
