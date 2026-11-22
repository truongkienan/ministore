import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { SORT_LABELS, ShopService, buildBrowseParams, sortOptionsFor } from './shop.service';
import { SHOP } from './api.config';
import { SORTS, ShopFilters } from './shop.types';

const BASE: ShopFilters = {
  q: null,
  category: null,
  sort: null,
  minPrice: null,
  maxPrice: null,
  page: 0,
  size: 12,
};

/**
 * The parameter builder — TASK-124, and the most important test in this task.
 *
 * `ShopService.browse` picks its own sort default and the choice is
 * CONTEXTUAL: no sort with no query sorts by name, no sort WITH a query sorts
 * by relevance. The server's comment explains why it cannot default in the
 * controller — "could not tell sort=name from sort omitted" — and the same is
 * true of this client.
 *
 * SENDING sort ON EVERY REQUEST IS THE OBVIOUS BUG, because a `<select>`
 * always has a value. The SQL orders by `ts_rank(...) DESC` for relevance and
 * by `p.name ASC` for name, so a search would come back alphabetical with
 * every result still a plausible match and NOTHING raised anywhere. These
 * tests are the only thing standing between that and shipping.
 */
describe('buildBrowseParams', () => {
  it('always sends page and size', () => {
    expect(buildBrowseParams(BASE)).toEqual({ page: 0, size: 12 });
  });

  /** THE ONE THAT MATTERS: absent, not 'name'. */
  it('OMITS sort entirely when none is chosen', () => {
    expect('sort' in buildBrowseParams(BASE)).toBe(false);
  });

  it('sends sort when the shopper chose one', () => {
    expect(buildBrowseParams({ ...BASE, sort: 'price_asc' })['sort']).toBe('price_asc');
  });

  /**
   * Still omitted with a query present, which is the case the bug would hide:
   * the server upgrades a queried browse to relevance precisely because the
   * parameter is missing.
   */
  it('still omits sort when searching, so the server can choose relevance', () => {
    const params = buildBrowseParams({ ...BASE, q: 'kale' });

    expect(params['q']).toBe('kale');
    expect('sort' in params).toBe(false);
  });

  it('trims the query and omits it when blank', () => {
    expect(buildBrowseParams({ ...BASE, q: '  kale  ' })['q']).toBe('kale');
    expect('q' in buildBrowseParams({ ...BASE, q: '   ' })).toBe(false);
    expect('q' in buildBrowseParams({ ...BASE, q: '' })).toBe(false);
  });

  it('omits an empty category rather than sending a blank one', () => {
    expect('category' in buildBrowseParams({ ...BASE, category: '' })).toBe(false);
    expect(buildBrowseParams({ ...BASE, category: 'greens' })['category']).toBe('greens');
  });

  /**
   * ZERO IS A MEANINGFUL MINIMUM and must not be dropped. A presence check
   * written as `if (filters.minPrice)` would discard it, which turns
   * "from free" into "no minimum" — the same answer by accident here, and the
   * wrong answer the moment a maximum is combined with it.
   */
  it('sends a zero minimum price rather than treating it as absent', () => {
    const params = buildBrowseParams({ ...BASE, minPrice: 0, maxPrice: 50 });

    expect(params['minPrice']).toBe(0);
    expect(params['maxPrice']).toBe(50);
  });

  it('omits both prices when neither is set', () => {
    const params = buildBrowseParams(BASE);

    expect('minPrice' in params).toBe(false);
    expect('maxPrice' in params).toBe(false);
  });

  it('carries a page beyond the first', () => {
    expect(buildBrowseParams({ ...BASE, page: 3 })['page']).toBe(3);
  });
});

/**
 * `sort=relevance` with no `q` is a 400 RELEVANCE_NEEDS_QUERY — probed live.
 * A select that can produce a 400 is a select that will, so the option is
 * withheld rather than offered and refused.
 */
describe('sortOptionsFor', () => {
  it('withholds relevance when there is no query', () => {
    expect(sortOptionsFor(false)).not.toContain('relevance');
  });

  it('offers relevance first once there is a query', () => {
    expect(sortOptionsFor(true)[0]).toBe('relevance');
  });

  it('offers the other four either way', () => {
    for (const option of ['name', 'price_asc', 'price_desc', 'newest'] as const) {
      expect(sortOptionsFor(false)).toContain(option);
      expect(sortOptionsFor(true)).toContain(option);
    }
  });

  /**
   * Every value offered must be one the server whitelists, or it is a 400
   * UNKNOWN_SORT waiting to happen. Checked against SORTS, which mirrors
   * ShopService's own Set.
   */
  it('offers nothing the server would reject', () => {
    for (const option of [...sortOptionsFor(true), ...sortOptionsFor(false)]) {
      expect(SORTS).toContain(option);
    }
  });

  /** A label for every value, so adding a sort cannot half-land. */
  it('labels every whitelisted sort', () => {
    for (const sort of SORTS) {
      expect(SORT_LABELS[sort]).toBeTruthy();
    }
  });
});

describe('ShopService.categories', () => {
  let http: HttpTestingController;
  let shop: ShopService;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    shop = TestBed.inject(ShopService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  /**
   * `defaultValue: []` so the filter strip can iterate before the response
   * arrives. A spinner over a row of category links would be worse than
   * showing "All" alone for one tick.
   */
  it('starts as an empty list rather than undefined', () => {
    expect(shop.categories.value()).toEqual([]);
  });

  /**
   * `tick()` IS WHAT MAKES THIS WORK, AND `whenStable()` DOES NOT — both
   * learned the hard way here.
   *
   * An httpResource schedules its fetch through an EFFECT rather than issuing
   * it on construction, so at the moment the resource exists nothing has been
   * requested: `expectOne` reported "found none", which reads like a wrong URL
   * rather than a timing problem.
   *
   * The obvious fix, `await ApplicationRef.whenStable()`, DEADLOCKS. An
   * unanswered HTTP request is itself a pending task, so whenStable waits for
   * the flush that the test has not reached yet and the test times out at five
   * seconds. `tick()` flushes effects synchronously without waiting on the
   * backend, which is the whole difference.
   */
  it('fetches the public category tree', async () => {
    TestBed.inject(ApplicationRef).tick();

    const request = http.expectOne(SHOP.categories);
    expect(request.request.method).toBe('GET');
    request.flush([
      { id: '1', name: 'Greens', slug: 'greens', description: '', displayOrder: 0, active: true, children: [] },
    ]);

    /*
     * AND whenStable() IS CORRECT *HERE*, after the flush — the resource's
     * value settles on a microtask, so a second tick() alone still reads the
     * default. tick() to schedule the request, whenStable() to settle the
     * response: each is wrong in the other's place.
     */
    await TestBed.inject(ApplicationRef).whenStable();
    expect(shop.categories.value().map((node) => node.slug)).toEqual(['greens']);
  });
});
