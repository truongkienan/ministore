/**
 * The shapes catalog-service's public endpoints return — TASK-124.
 *
 * Mirrored from the Java records rather than inferred from one response, so
 * the optional fields are optional here for the same reasons they are there.
 */

/**
 * `common`'s PageResponse. **`content` / `totalElements`, NOT `items` /
 * `totalItems`** — the dashboard's audit endpoint uses the latter because it
 * predates this envelope, and v11.24 records a client reading the wrong keys
 * getting an empty table and no error at all. This is the standard one.
 */
export interface PageResponse<T> {
  readonly content: readonly T[];
  readonly page: number;
  readonly size: number;
  readonly totalElements: number;
  readonly totalPages: number;
  readonly first: boolean;
  readonly last: boolean;
}

/**
 * One tile on the shop page — ShopProductCardResponse.
 *
 * `currency` IS PER PRODUCT, not a store setting: Q-007's currency half is
 * already answered and there is no single store currency, so each tile formats
 * its own price. See money.ts for why that matters more than it sounds.
 *
 * `discountPercent` IS COMPUTED SERVER-SIDE and the Java record says why —
 * "so every client rounds it the same way". It is null rather than 0 when
 * there is no discount, so the badge must test for null and not for falsiness,
 * or a genuine 0% would be indistinguishable from no discount.
 *
 * `imageUrl` IS NULLABLE AND IS NULL IN PRACTICE — the one published product
 * in the development database has no image. Every tile needs a fallback.
 */
export interface ShopProductCard {
  readonly id: string;
  readonly name: string;
  readonly slug: string;
  readonly unitCode: string;
  readonly price: number;
  readonly currency: string;
  readonly compareAtPrice: number | null;
  readonly discountPercent: number | null;
  readonly imageUrl: string | null;
  readonly averageRating: number;
  readonly reviewCount: number;
}

/**
 * CategoryTreeNode — nested, with no parentId. The Java record explains the
 * omission: "position is expressed by where the node sits, and sending both
 * invites them to disagree."
 *
 * THE TEMPLATE'S CATEGORY FILTER IS A FLAT HORIZONTAL LIST and this is a tree,
 * so the shop page renders TOP-LEVEL nodes only. That is complete coverage
 * rather than a compromise: ShopService filters by `findSubtreeIdsBySlug`, so
 * choosing a parent already includes everything beneath it. A child slug still
 * works as a deep link even though no control offers one.
 */
export interface CategoryNode {
  readonly id: string;
  readonly name: string;
  readonly slug: string;
  readonly description: string;
  readonly displayOrder: number;
  readonly active: boolean;
  readonly children: readonly CategoryNode[];
}

/**
 * One purchasable variant — VariantResponse. TASK-125.
 *
 * EVERY ACTION KEYS ON THE VARIANT, NOT THE PRODUCT: both
 * `POST /cart/items` and `POST /wishlist/items` take a `variantId`, so variant
 * selection gates add-to-cart and add-to-wishlist alike. A product page that
 * lets either fire before a variant is chosen is sending null to a @NotNull.
 *
 * `price` AND `currency` ARE PER VARIANT, which is Q-007's recorded design —
 * there is no store currency, and two variants of one product could in
 * principle differ. So the displayed price changes with the selection.
 *
 * `attributes` is a free-form map (empty for the probe product). It is what a
 * richer picker would render; the template's select shows `name`.
 */
export interface ProductVariant {
  readonly id: string;
  readonly sku: string;
  readonly name: string;
  readonly price: number;
  readonly currency: string;
  readonly compareAtPrice: number | null;
  readonly attributes: Record<string, unknown>;
  readonly isDefault: boolean;
}

/**
 * One image — ImageResponse.
 *
 * `variantId` IS NULLABLE AND THAT IS THE INTERESTING PART: an image either
 * belongs to one variant or to the product as a whole. So the gallery shows
 * the selected variant's images plus the product-level ones, rather than all
 * of them — otherwise picking "500g" would display the 1kg photograph.
 */
export interface ProductImage {
  readonly id: string;
  readonly variantId: string | null;
  readonly url: string;
  readonly altText: string;
  readonly displayOrder: number;
  readonly isPrimary: boolean;
}

/** CategoryRefResponse — just enough to link back to the shop filtered. */
export interface CategoryRef {
  readonly id: string;
  readonly name: string;
  readonly slug: string;
}

/**
 * The product-detail response — ShopProductResponse, whose own comment notes
 * it is "deliberately not ProductResponse: that one carries status,
 * averageRating bookkeeping and admin-only shape."
 *
 * A MISSING *OR UNPUBLISHED* PRODUCT IS A 404, NOT A 403. Probed for missing
 * (`RESOURCE_NOT_FOUND`), and v11.21 records the unpublished case taking the
 * same path deliberately — a 403 would confirm the product exists.
 *
 * `images` AND `categories` ARE BOTH EMPTY for the one product in the
 * development database, so the gallery's and breadcrumb's empty paths are the
 * normal paths here rather than edge cases.
 */
export interface ShopProduct {
  readonly id: string;
  readonly name: string;
  readonly slug: string;
  readonly description: string;
  readonly unitCode: string;
  readonly averageRating: number;
  readonly reviewCount: number;
  readonly variants: readonly ProductVariant[];
  readonly images: readonly ProductImage[];
  readonly categories: readonly CategoryRef[];
}

/** The five values ShopService whitelists. Anything else is a 400 UNKNOWN_SORT. */
export const SORTS = ['name', 'price_asc', 'price_desc', 'newest', 'relevance'] as const;
export type Sort = (typeof SORTS)[number];

/** What the shop page sends. Every nullable field means "omit the parameter". */
export interface ShopFilters {
  readonly q: string | null;
  readonly category: string | null;
  readonly sort: Sort | null;
  readonly minPrice: number | null;
  readonly maxPrice: number | null;
  readonly page: number;
  readonly size: number;
}
