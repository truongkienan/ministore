import { Injectable } from '@angular/core';
import { httpResource } from '@angular/common/http';
import { SHOP } from './api.config';
import { CategoryNode, ShopFilters, Sort } from './shop.types';

/**
 * THE PARAMETER THAT MUST BE OMITTED RATHER THAN DEFAULTED — TASK-124, and
 * this function exists to make that testable in isolation.
 *
 * `ShopService.browse` chooses its own sort default and the choice is
 * CONTEXTUAL: no sort with no query sorts by name, no sort WITH a query sorts
 * by relevance. The server's own comment explains why it cannot do this in the
 * controller — "Defaulting in the controller could not tell sort=name from
 * sort omitted" — and exactly the same is true here.
 *
 * A `<select>` ALWAYS HAS A VALUE, so the obvious implementation sends `sort`
 * on every request. That silently defeats relevance ranking: the SQL orders by
 * `ts_rank(...) DESC` for relevance and by `p.name ASC` for name, so a search
 * for "kale" comes back alphabetical, every result is still a plausible match,
 * and NOTHING ERRORS. The only symptom is that the best match is not first —
 * which is invisible unless someone compares two orderings by hand.
 *
 * So the select's empty option means "omitted", and params are built by
 * PRESENCE rather than by value.
 *
 * EVERY SORT ALSO FALLS BACK TO `p.name ASC` as its final tiebreaker, which is
 * worth knowing for pagination: ordering is total, so a product cannot appear
 * on two pages or on neither as the shopper walks through them.
 */
export function buildBrowseParams(filters: ShopFilters): Record<string, string | number> {
  const params: Record<string, string | number> = {
    page: filters.page,
    size: filters.size,
  };

  if (filters.q !== null && filters.q.trim() !== '') {
    params['q'] = filters.q.trim();
  }
  if (filters.category !== null && filters.category !== '') {
    params['category'] = filters.category;
  }
  if (filters.sort !== null) {
    params['sort'] = filters.sort;
  }
  if (filters.minPrice !== null) {
    params['minPrice'] = filters.minPrice;
  }
  if (filters.maxPrice !== null) {
    params['maxPrice'] = filters.maxPrice;
  }

  return params;
}

/**
 * Which sort options a shopper may choose, given whether they have searched.
 *
 * `relevance` IS REFUSED WITHOUT A QUERY — a 400 RELEVANCE_NEEDS_QUERY, probed
 * live. So the option is withheld while the search box is empty rather than
 * offered, sent, and rejected: a select that can produce a 400 is a select
 * that will.
 */
export function sortOptionsFor(hasQuery: boolean): readonly Sort[] {
  const common: readonly Sort[] = ['name', 'price_asc', 'price_desc', 'newest'];
  return hasQuery ? ['relevance', ...common] : common;
}

/** Labels for the select. Kept beside the values so a new sort needs both. */
export const SORT_LABELS: Record<Sort, string> = {
  relevance: 'Best match',
  name: 'Name (A–Z)',
  price_asc: 'Price (low to high)',
  price_desc: 'Price (high to low)',
  newest: 'Newest first',
};

@Injectable({ providedIn: 'root' })
export class ShopService {
  /**
   * The category tree, fetched once.
   *
   * A ROOT-LEVEL RESOURCE RATHER THAN ONE PER PAGE, because the request
   * depends on nothing: every page that needs categories wants the same list,
   * and a resource here is fetched once and shared rather than re-requested
   * on each navigation to /shop.
   *
   * defaultValue: [] so the template can iterate before the response arrives
   * without an @if around every use — the loading state for a filter strip is
   * reasonably "no filters yet", not a spinner.
   */
  readonly categories = httpResource<readonly CategoryNode[]>(() => SHOP.categories, {
    defaultValue: [],
  });
}
