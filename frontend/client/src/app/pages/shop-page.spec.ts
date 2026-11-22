import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { TestRequest } from '@angular/common/http/testing';
import { appConfig } from '../app.config';
import { SHOP } from '../core/api.config';
import { PageResponse, ShopProductCard } from '../core/shop.types';

/** The one product actually in the development database. */
const SPINACH: ShopProductCard = {
  id: '01a18856-eee7-74ef-bfcf-893d8e3af013',
  name: 'Live Probe Spinach',
  slug: 'live-probe-spinach',
  unitCode: 'kg',
  price: 125.5,
  currency: 'VND',
  compareAtPrice: null,
  discountPercent: null,
  imageUrl: null,
  averageRating: 0,
  reviewCount: 0,
};

function pageOf(items: ShopProductCard[], page = 0, total = items.length): PageResponse<ShopProductCard> {
  const size = 12;
  const totalPages = Math.ceil(total / size);
  return {
    content: items,
    page,
    size,
    totalElements: total,
    totalPages,
    first: page === 0,
    last: page >= totalPages - 1,
  };
}

/**
 * The shop — TASK-124.
 *
 * DRIVEN THROUGH RouterTestingHarness WITH REAL URLS, because the filters live
 * in the URL rather than in component state. Setting inputs by hand would test
 * a component this application never constructs; navigating exercises the
 * query-parameter binding TASK-121 enabled, which is the actual mechanism.
 *
 * THE TIMING RULES, LEARNED IN shop.service.spec.ts: tick() flushes the effect
 * that SCHEDULES a resource's request, and whenStable() settles the response
 * once flushed. whenStable() before the flush DEADLOCKS, because an unanswered
 * request is itself a pending task.
 */
describe('ShopPage', () => {
  let http: HttpTestingController;
  let app: ApplicationRef;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    app = TestBed.inject(ApplicationRef);
  });

  afterEach(() => localStorage.clear());

  /** Opens /shop at `url` and answers the category request. */
  async function open(url = '/shop') {
    const harness = await RouterTestingHarness.create(url);
    app.tick();

    const categories = http.match((r) => r.url === SHOP.categories);
    for (const request of categories) {
      request.flush([
        { id: 'c1', name: 'Greens', slug: 'greens', description: '', displayOrder: 0, active: true, children: [] },
        { id: 'c2', name: 'Fruit', slug: 'fruit', description: '', displayOrder: 1, active: true, children: [] },
      ]);
    }

    return { harness, dom: () => harness.routeNativeElement as HTMLElement };
  }

  /**
   * The outstanding browse requests.
   *
   * SINGLE-USE: HttpTestingController.match() REMOVES what it returns, so
   * calling this twice in one test gets an empty array the second time. Four
   * tests read params from one call and tried to flush from another, and
   * failed with "Cannot read properties of undefined".
   */
  function browse(): TestRequest[] {
    return http.match((r) => r.url === SHOP.products);
  }

  /**
   * Drains, flushes and re-drains until the page has settled.
   *
   * app.whenStable() CANNOT BE USED HERE AT ALL, and five tests timed out at
   * five seconds proving it. Two pending things feed each other: a navigation
   * in flight has not yet queued the browse request, so there is nothing to
   * flush yet; and once it does queue one, whenStable waits for an answer that
   * the awaiting test can no longer provide. Awaiting first deadlocks on the
   * request, flushing first finds nothing.
   *
   * So this interleaves instead — let the navigation's promises progress, tick
   * to schedule the resource's fetch, flush whatever appeared, repeat. No
   * single ordering of tick/flush/await works, which is why it is a loop.
   */
  async function settle(
    harness: { detectChanges: () => void },
    response: PageResponse<ShopProductCard> = pageOf([SPINACH]),
  ) {
    for (let pass = 0; pass < 6; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
      for (const request of http.match((r) => r.url === SHOP.products)) {
        request.flush(response);
      }
    }
    harness.detectChanges();
  }

  describe('the request it builds', () => {
    /**
     * THE ASSERTION THIS WHOLE TASK TURNS ON. A plain visit must send no
     * `sort`, so the server applies its own contextual default. Sending
     * `sort=name` here would be invisible: results still arrive, still look
     * right, and search would silently lose relevance ranking.
     */
    it('sends no sort parameter on a plain visit', async () => {
      await open('/shop');

      const requests = browse();
      expect(requests.length).toBe(1);
      expect(requests[0].request.params.has('sort')).toBe(false);
      expect(requests[0].request.params.get('page')).toBe('0');
      expect(requests[0].request.params.get('size')).toBe('12');
      requests[0].flush(pageOf([SPINACH]));
    });

    /** And still none when searching, which is the case that matters. */
    it('sends no sort parameter when searching', async () => {
      await open('/shop?q=spinach');

      const requests = browse();
      expect(requests[0].request.params.get('q')).toBe('spinach');
      expect(requests[0].request.params.has('sort')).toBe(false);
      requests[0].flush(pageOf([SPINACH]));
    });

    it('sends the sort the shopper chose', async () => {
      await open('/shop?sort=price_desc');

      const requests = browse();
      expect(requests[0].request.params.get('sort')).toBe('price_desc');
      requests[0].flush(pageOf([SPINACH]));
    });

    /**
     * `?sort=cheapest` IS A URL A SHOPPER CAN TYPE, and passing it through
     * would return a 400 UNKNOWN_SORT — an error they did not cause and cannot
     * act on. Dropped against the whitelist instead.
     */
    it('drops a sort value the server does not recognise', async () => {
      await open('/shop?sort=cheapest');

      const requests = browse();
      expect(requests[0].request.params.has('sort')).toBe(false);
      requests[0].flush(pageOf([SPINACH]));
    });

    /**
     * `sort=relevance` WITHOUT `q` IS A 400 RELEVANCE_NEEDS_QUERY — probed
     * live. Dropped rather than sent, so a stale bookmark cannot produce it.
     */
    it('drops relevance when there is no query to rank against', async () => {
      await open('/shop?sort=relevance');

      const requests = browse();
      expect(requests[0].request.params.has('sort')).toBe(false);
      requests[0].flush(pageOf([SPINACH]));
    });

    it('keeps relevance when there is a query', async () => {
      await open('/shop?q=spinach&sort=relevance');

      const requests = browse();
      expect(requests[0].request.params.get('sort')).toBe('relevance');
      requests[0].flush(pageOf([SPINACH]));
    });

    it('passes the category and the price range through', async () => {
      await open('/shop?category=greens&minPrice=10&maxPrice=90');

      const requests = browse();
      const params = requests[0].request.params;
      expect(params.get('category')).toBe('greens');
      expect(params.get('minPrice')).toBe('10');
      expect(params.get('maxPrice')).toBe('90');
      requests[0].flush(pageOf([SPINACH]));
    });

    /**
     * `minPrice > maxPrice` IS A 400 INVALID_PRICE_RANGE. The resource returns
     * undefined for an invalid range, which suppresses the request entirely —
     * so no round trip is wasted asking a question the server will refuse.
     */
    it('makes no request at all for an impossible price range', async () => {
      const { dom } = await open('/shop?minPrice=100&maxPrice=5');

      expect(browse().length).toBe(0);
      expect(dom().textContent).toContain('must not be higher than the maximum');
    });

    /**
     * `page` ARRIVES AS A STRING AND MUST BECOME A NUMBER. v11.32 records a
     * missing query parameter binding as `undefined` over its default — here
     * that would make `page` undefined, `parseInt(undefined)` NaN, and the
     * request carry `page=NaN`, which fails nowhere near the mistake.
     */
    it('defaults the page to zero rather than NaN', async () => {
      await open('/shop');

      const requests = browse();
      expect(requests[0].request.params.get('page')).toBe('0');
      requests[0].flush(pageOf([SPINACH]));
    });

    it('carries a page beyond the first', async () => {
      await open('/shop?page=2');

      const requests = browse();
      expect(requests[0].request.params.get('page')).toBe('2');
      requests[0].flush(pageOf([SPINACH], 2, 40));
    });

    it('ignores a page that is not a number', async () => {
      await open('/shop?page=banana');

      const requests = browse();
      expect(requests[0].request.params.get('page')).toBe('0');
      requests[0].flush(pageOf([SPINACH]));
    });
  });

  describe('the states the expected result names', () => {
    it('shows a loading state before the response arrives', async () => {
      const { dom } = await open('/shop');

      expect(dom().querySelector('[role="status"]')?.textContent).toContain('Loading products');

      browse()[0].flush(pageOf([SPINACH]));
    });

    it('renders a tile per product once loaded', async () => {
      const { harness, dom } = await open('/shop');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      expect(dom().querySelectorAll('app-product-card').length).toBe(1);
      expect(dom().textContent).toContain('Live Probe Spinach');
      expect(dom().textContent).toContain('1 product');
    });

    /**
     * THE LOADING BRANCH MUST PRECEDE THE EMPTY ONE, and that ordering is the
     * only thing stopping "No products match" from flashing on every load:
     * before a response, `totalElements` is unknown and the empty test is
     * trivially true.
     *
     * A break probe taught this. The component used to carry an isLoading
     * guard inside `isEmpty` as well, and removing it failed nothing — the
     * template was already doing the work. So the assertion is on the
     * precedence rather than on the guard, which is what would actually
     * regress if someone reordered the branches.
     */
    it('shows loading, not the empty state, before a response arrives', async () => {
      const { dom } = await open('/shop');

      expect(dom().querySelector('[role="status"]')?.textContent).toContain('Loading products');
      expect(dom().textContent).not.toContain('No products match');

      browse()[0].flush(pageOf([]));
    });

    it('shows the empty state once an empty response arrives', async () => {
      const { harness, dom } = await open('/shop');
      browse()[0].flush(pageOf([]));
      await settle(harness, pageOf([]));

      expect(dom().textContent).toContain('No products match');
      expect(dom().querySelector('[role="status"]')).toBeNull();
    });

    /**
     * WORDED SO IT DOES NOT OVERCLAIM. An unknown category returns 200 with an
     * empty page, so this state cannot tell "nothing matches" from "no such
     * category" — and search applies no stemming, probed: "spinaches" finds
     * nothing where "spinach" finds a product. So it suggests fewer words
     * rather than implying the shop is empty.
     */
    it('suggests fewer words when a search found nothing', async () => {
      const { harness, dom } = await open('/shop?q=spinaches');
      browse()[0].flush(pageOf([]));
      await settle(harness);

      expect(dom().textContent).toContain('Nothing found for');
      expect(dom().textContent).toContain('fewer or shorter words');
      expect(dom().textContent).not.toContain('out of stock');
    });

    it('shows the server’s message when the request fails', async () => {
      const { harness, dom } = await open('/shop');
      browse()[0].flush(
        { status: 500, code: 'INTERNAL', message: 'The shop is temporarily unavailable.' },
        { status: 500, statusText: 'Server Error' },
      );
      await settle(harness);

      expect(dom().querySelector('.alert-danger')?.textContent).toContain(
        'The shop is temporarily unavailable.',
      );
      expect(dom().querySelectorAll('app-product-card').length).toBe(0);
    });

    it('hides the pager for a single page of results', async () => {
      const { harness, dom } = await open('/shop');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      expect(dom().querySelector('.block-27')).toBeNull();
    });

    it('shows the pager when there is more than one page', async () => {
      const { harness, dom } = await open('/shop');
      browse()[0].flush(pageOf([SPINACH], 0, 40));
      await settle(harness);

      expect(dom().querySelector('.block-27')).toBeTruthy();
    });
  });

  describe('the category filter', () => {
    it('renders the template’s flat list from the live tree', async () => {
      const { harness, dom } = await open('/shop');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      const labels = Array.from(dom().querySelectorAll('.product-category a')).map((a) =>
        a.textContent?.trim(),
      );
      expect(labels).toEqual(['All', 'Greens', 'Fruit']);
    });

    it('marks All active with no category chosen', async () => {
      const { harness, dom } = await open('/shop');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      const all = dom().querySelector('.product-category a')!;
      expect(all.classList.contains('active')).toBe(true);
    });

    it('marks the chosen category active instead', async () => {
      const { harness, dom } = await open('/shop?category=greens');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      const links = Array.from(dom().querySelectorAll('.product-category a'));
      expect(links[0].classList.contains('active')).toBe(false);
      expect(links[1].classList.contains('active')).toBe(true);
    });
  });

  describe('the URL as the source of truth', () => {
    it('puts a search into the URL rather than into component state', async () => {
      const { harness, dom } = await open('/shop');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      const input = dom().querySelector<HTMLInputElement>('#shop-search')!;
      input.value = 'kale';
      input.dispatchEvent(new Event('change'));
      await settle(harness, pageOf([]));

      expect(TestBed.inject(Router).url).toContain('q=kale');
    });

    /**
     * ANY CHANGE OTHER THAN THE PAGE RESETS TO PAGE 0. Filtering from page 4
     * onto a two-page result set otherwise leaves the shopper on an empty grid
     * that is not empty — the commonest pagination bug there is, and it reads
     * as "the filter broke".
     */
    it('resets to the first page when a filter changes', async () => {
      const { harness, dom } = await open('/shop?page=3');
      browse()[0].flush(pageOf([SPINACH], 3, 60));
      await settle(harness);

      const input = dom().querySelector<HTMLInputElement>('#shop-search')!;
      input.value = 'kale';
      input.dispatchEvent(new Event('change'));
      await settle(harness);

      const url = TestBed.inject(Router).url;
      expect(url).toContain('q=kale');
      expect(url).not.toContain('page=3');
    });

    it('keeps the other filters when one changes', async () => {
      const { harness, dom } = await open('/shop?category=greens&minPrice=10');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      dom().querySelector<HTMLSelectElement>('#shop-sort')!.value = 'newest';
      dom().querySelector<HTMLSelectElement>('#shop-sort')!.dispatchEvent(new Event('change'));
      await settle(harness);

      const url = TestBed.inject(Router).url;
      expect(url).toContain('category=greens');
      expect(url).toContain('minPrice=10');
      expect(url).toContain('sort=newest');
    });

    it('clears every filter at once', async () => {
      const { harness, dom } = await open('/shop?q=kale&category=greens&sort=newest&page=2');
      browse()[0].flush(pageOf([SPINACH], 2, 40));
      await settle(harness);

      Array.from(dom().querySelectorAll<HTMLButtonElement>('button')).find(
        (b) => b.textContent?.trim() === 'Clear',
      )!.click();
      await settle(harness);

      expect(TestBed.inject(Router).url).toBe('/shop');
    });
  });

  describe('the sort control', () => {
    it('withholds Best match while the search box is empty', async () => {
      const { harness, dom } = await open('/shop');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      const options = Array.from(dom().querySelectorAll<HTMLOptionElement>('#shop-sort option')).map(
        (o) => o.value,
      );
      expect(options).not.toContain('relevance');
      expect(options[0]).toBe('');
    });

    it('offers Best match once there is a query', async () => {
      const { harness, dom } = await open('/shop?q=spinach');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      const options = Array.from(dom().querySelectorAll<HTMLOptionElement>('#shop-sort option')).map(
        (o) => o.value,
      );
      expect(options).toContain('relevance');
    });

    /** The empty option means "omitted", so it must be selectable back to it. */
    it('returns to the server’s default when the empty option is chosen', async () => {
      const { harness, dom } = await open('/shop?sort=newest');
      browse()[0].flush(pageOf([SPINACH]));
      await settle(harness);

      const select = dom().querySelector<HTMLSelectElement>('#shop-sort')!;
      select.value = '';
      select.dispatchEvent(new Event('change'));
      await settle(harness);

      expect(TestBed.inject(Router).url).not.toContain('sort=');
    });
  });
});
