import { Component, computed, inject, input } from '@angular/core';
import { httpResource } from '@angular/common/http';
import { Router } from '@angular/router';
import { SHOP } from '../core/api.config';
import { ShopService, SORT_LABELS, buildBrowseParams, sortOptionsFor } from '../core/shop.service';
import { PageResponse, Sort, SORTS, ShopFilters, ShopProductCard } from '../core/shop.types';
import { ProductCard } from '../shared/product-card';
import { Pagination } from '../shared/pagination';
import { messageFor } from '../core/api-error';
import { HttpErrorResponse } from '@angular/common/http';
import { ScrollReveal } from '../shared/scroll-reveal';

/** The template's grid is four tiles wide, so twelve is exactly three rows. */
const PAGE_SIZE = 12;

/**
 * The shop — TASK-124.
 *
 * THE FILTERS LIVE IN THE URL, NOT IN COMPONENT STATE, and that is the
 * architectural decision this page turns on. `/shop?q=kale&category=greens`
 * is shareable and bookmarkable, the back button walks back through a filter
 * session instead of leaving the shop, and TASK-121 already passed
 * `withComponentInputBinding()` so every parameter arrives as an input for
 * free. Holding them in signals instead would give a shop whose URL never
 * changes — one where a shopper cannot send anyone a link to what they are
 * looking at.
 *
 * EVERY INPUT IS NULLABLE WITH ITS FALLBACK IN A computed, and with six of
 * them the reason matters more than it did in TASK-123: under
 * withComponentInputBinding a MISSING query parameter is bound as `undefined`,
 * overwriting the input's own default. `input<number>(0)` for `page` would
 * therefore hold undefined on a plain visit to /shop, and `page * size`
 * becomes NaN — which reaches the server as `page=NaN` rather than failing
 * anywhere near the mistake. v11.32 records the same trap costing a bug on the
 * login page's returnUrl.
 *
 * THE THREE 400s THIS UI CANNOT PRODUCE, each probed live:
 *   - sort=relevance with no q  -> RELEVANCE_NEEDS_QUERY. The option is
 *     withheld while the box is empty rather than offered and refused.
 *   - an unrecognised sort      -> UNKNOWN_SORT. The value is validated
 *     against the whitelist before it leaves, because it arrives from a URL a
 *     shopper can type.
 *   - minPrice > maxPrice       -> INVALID_PRICE_RANGE, checked here.
 *
 * AN UNKNOWN CATEGORY IS NOT AN ERROR. `?category=nonsense` returns 200 with
 * an empty page, so this page cannot distinguish "nothing matches" from "no
 * such category" — and the empty state is worded so it does not claim to.
 *
 * SEARCH DOES NO STEMMING. The query uses `websearch_to_tsquery('simple', …)`,
 * and 'simple' applies no dictionary: probed, "spinach" matches and
 * "spinaches" returns nothing. So the empty state suggests fewer words rather
 * than implying the catalogue is empty. A backend choice (TASK-066) and not
 * something this page can fix.
 */
@Component({
  selector: 'app-shop-page',
  imports: [Pagination, ProductCard, ScrollReveal],
  templateUrl: './shop-page.html',
})
export class ShopPage {
  private readonly router = inject(Router);
  private readonly shop = inject(ShopService);

  readonly q = input<string | undefined>(undefined);
  readonly category = input<string | undefined>(undefined);
  readonly sort = input<string | undefined>(undefined);
  readonly minPrice = input<string | undefined>(undefined);
  readonly maxPrice = input<string | undefined>(undefined);
  readonly page = input<string | undefined>(undefined);

  protected readonly categories = this.shop.categories;
  protected readonly sortLabels = SORT_LABELS;

  /** Top-level only: the template's filter is a flat horizontal list, and
   *  filtering a parent already covers its subtree server-side. */
  protected readonly topLevel = computed(() => this.categories.value());

  protected readonly searchTerm = computed(() => this.q()?.trim() ?? '');
  protected readonly hasQuery = computed(() => this.searchTerm() !== '');
  protected readonly sortOptions = computed(() => sortOptionsFor(this.hasQuery()));

  /**
   * The chosen sort, or null for "let the server decide".
   *
   * VALIDATED AGAINST THE WHITELIST because this arrives from the URL, which a
   * shopper can edit — `?sort=cheapest` would otherwise reach the server as a
   * 400 UNKNOWN_SORT and show the shopper an error they did not cause.
   * `relevance` is additionally dropped without a query, which is the other
   * 400.
   */
  protected readonly activeSort = computed<Sort | null>(() => {
    const raw = this.sort();
    if (raw === undefined || !(SORTS as readonly string[]).includes(raw)) {
      return null;
    }
    const value = raw as Sort;
    return value === 'relevance' && !this.hasQuery() ? null : value;
  });

  protected readonly minValue = computed(() => toPrice(this.minPrice()));
  protected readonly maxValue = computed(() => toPrice(this.maxPrice()));

  /** Checked here so the server's INVALID_PRICE_RANGE is never provoked. */
  protected readonly rangeInvalid = computed(() => {
    const min = this.minValue();
    const max = this.maxValue();
    return min !== null && max !== null && min > max;
  });

  protected readonly pageIndex = computed(() => {
    const parsed = Number.parseInt(this.page() ?? '0', 10);
    return Number.isFinite(parsed) && parsed > 0 ? parsed : 0;
  });

  private readonly filters = computed<ShopFilters>(() => ({
    q: this.hasQuery() ? this.searchTerm() : null,
    category: this.category() ?? null,
    sort: this.activeSort(),
    minPrice: this.minValue(),
    maxPrice: this.maxValue(),
    page: this.pageIndex(),
    size: PAGE_SIZE,
  }));

  /**
   * Re-fetches whenever the filters change, which is whenever the URL does.
   *
   * RETURNING undefined SUPPRESSES THE REQUEST ENTIRELY, which is how an
   * invalid price range avoids a round trip: there is no point asking the
   * server a question it will refuse, and the page shows the range message
   * instead.
   */
  protected readonly products = httpResource<PageResponse<ShopProductCard>>(() =>
    this.rangeInvalid() ? undefined : { url: SHOP.products, params: buildBrowseParams(this.filters()) },
  );

  /*
   * hasValue(), NOT value()?. — a latent crash TASK-125 found in this file.
   * Reading `value()` on an errored resource THROWS ("Resource is currently in
   * an error state"), so optional chaining buys nothing: there is no value to
   * chain from. These two survived TASK-124 only because the template's branch
   * order never evaluates them while `errorMessage()` is non-null — correct by
   * accident, and one reordering away from crashing the error page itself.
   */
  protected readonly items = computed<readonly ShopProductCard[]>(() =>
    this.products.hasValue() ? this.products.value().content : [],
  );

  protected readonly total = computed(() =>
    this.products.hasValue() ? this.products.value().totalElements : 0,
  );

  /**
   * Simply "nothing came back".
   *
   * IT CARRIES NO isLoading GUARD, AND A BREAK PROBE IS WHY. The first version
   * read `!isLoading() && error() === undefined && total() === 0`, on the
   * reasoning that otherwise "no products match" would flash during every
   * load. Removing those guards failed NO test — because what actually
   * prevents the flash is the TEMPLATE's branch order: `@if (isLoading())`
   * and `@else if (errorMessage())` both precede the empty branch, so it is
   * unreachable while either holds.
   *
   * So the guards were belt on top of a belt, and the test that claimed to
   * cover them was passing for a different reason. The ordering is the real
   * mechanism and it is the ordering that is now tested.
   */
  protected readonly isEmpty = computed(() => this.total() === 0);

  protected readonly errorMessage = computed(() => {
    const error = this.products.error();
    if (error === undefined) {
      return null;
    }
    return error instanceof HttpErrorResponse ? messageFor(error) : 'Something went wrong. Please try again.';
  });

  /**
   * Every control routes rather than mutating state, so the URL stays the
   * single source of truth and the back button keeps working.
   *
   * ANY CHANGE OTHER THAN THE PAGE RESETS TO PAGE 0. Filtering from page 4
   * onto a result set with two pages would otherwise leave the shopper
   * looking at an empty grid that is not empty — the commonest pagination bug
   * there is, and it reads as "the filter broke".
   *
   * null REMOVES a parameter rather than setting it blank, so the URL carries
   * only what is actually applied.
   */
  protected apply(changes: Record<string, string | number | null>): void {
    const next: Record<string, string | number | null> = { ...changes };
    if (!('page' in changes)) {
      next['page'] = null;
    }

    void this.router.navigate([], {
      queryParams: next,
      queryParamsHandling: 'merge',
    });
  }

  protected onSearch(value: string): void {
    this.apply({ q: value.trim() === '' ? null : value.trim() });
  }

  protected onSort(value: string): void {
    this.apply({ sort: value === '' ? null : value });
  }

  protected onCategory(slug: string | null): void {
    this.apply({ category: slug });
  }

  protected onPrice(min: string, max: string): void {
    this.apply({
      minPrice: min.trim() === '' ? null : min.trim(),
      maxPrice: max.trim() === '' ? null : max.trim(),
    });
  }

  protected onPage(index: number): void {
    this.apply({ page: index === 0 ? null : index });
  }

  protected clearAll(): void {
    void this.router.navigate([], { queryParams: {} });
  }
}

/** A price from the URL, or null. Rejects negatives and anything unparseable. */
function toPrice(raw: string | undefined): number | null {
  if (raw === undefined || raw.trim() === '') {
    return null;
  }
  const value = Number(raw);
  return Number.isFinite(value) && value >= 0 ? value : null;
}
