/**
 * cart-service's response shapes — TASK-125, copied from a live response
 * rather than inferred.
 */

/**
 * One line, already enriched by TASK-085 with name, image, price and stock.
 *
 * `unitPrice` AND `lineTotal` ARE DECIMAL STRINGS, not numbers — "251.0000"
 * in the live response. That is deliberate on the server's side and must be
 * respected here: parsing them to `number` for arithmetic reintroduces the
 * float rounding the string exists to avoid. They are for display and for
 * passing back, not for summing in JavaScript.
 *
 * `imageUrl` IS AN EMPTY STRING when absent, not null — different from the
 * shop card's `null` for the same concept. So a falsiness check works here
 * and a null check does not, which is exactly the kind of difference that
 * makes one of two near-identical components silently wrong.
 *
 * `available` and `sufficient` come from inventory and are ADVISORY: stock is
 * enforced at checkout, so a line can be insufficient and still sit in the
 * cart.
 */
export interface CartLine {
  readonly variantId: string;
  readonly quantity: number;
  readonly productName: string;
  readonly variantName: string;
  readonly sku: string;
  readonly unitCode: string;
  readonly productSlug: string;
  readonly imageUrl: string;
  readonly imageAlt: string;
  readonly unitPrice: string;
  readonly lineTotal: string;
  readonly purchasable: boolean;
  readonly available: number;
  readonly sufficient: boolean;
}

/**
 * The whole cart.
 *
 * `unknownVariantIds` MIRRORS THE PROTO rather than stuffing null-filled lines
 * into `lines`. The server's comment quotes database-design.md: "A cart can
 * legitimately hold a variant whose product was archived or whose variant no
 * longer exists; the caller needs to know which lines to drop." TASK-126 owns
 * offering that; this task only needs the badge count.
 *
 * `currency` IS NULL FOR AN EMPTY CART — "it has no currency and accepts
 * anything." So a formatter must not assume one before the first line lands.
 *
 * `availabilityKnown` IS FALSE WHEN INVENTORY COULD NOT BE REACHED, and the
 * cart is still served: "a cart without stock warnings is complete and
 * correct, and the warning is advisory since stock is enforced at checkout."
 * Deliberately asymmetric against catalog, which fails the request outright.
 */
export interface CartResponse {
  readonly lines: readonly CartLine[];
  readonly unknownVariantIds: readonly string[];
  readonly currency: string | null;
  readonly lineCount: number;
  readonly totalQuantity: number;
  readonly total: string;
  readonly availabilityKnown: boolean;
}
