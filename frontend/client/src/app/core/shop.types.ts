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
