import { vi } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { HttpTestingController, TestRequest, provideHttpClientTesting } from '@angular/common/http/testing';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from '../app.config';
import { SHOP } from '../core/api.config';
import { CategoryNode, PageResponse, ShopProductCard } from '../core/shop.types';

/** The one product actually in the development database — v11.33. */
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

function card(overrides: Partial<ShopProductCard> = {}): ShopProductCard {
  return { ...SPINACH, ...overrides };
}

function category(overrides: Partial<CategoryNode> = {}): CategoryNode {
  return {
    id: 'c1',
    name: 'Greens',
    slug: 'greens',
    description: '',
    displayOrder: 0,
    active: true,
    children: [],
    ...overrides,
  } as CategoryNode;
}

function pageOf(items: ShopProductCard[]): PageResponse<ShopProductCard> {
  return {
    content: items,
    page: 0,
    size: 4,
    totalElements: items.length,
    totalPages: 1,
    first: true,
    last: true,
  };
}

/**
 * The storefront's front door — TASK-206.
 *
 * DRIVEN THROUGH RouterTestingHarness at '/', not by constructing the
 * component. The page is reached by routing and TASK-206 repointed that route
 * off `PlaceholderPage`, so navigating is what proves the wiring rather than
 * the class.
 *
 * THE TIMING RULES ARE v11.33's, and each costs a failing run to rediscover:
 * `tick()` flushes the effect that SCHEDULES an `httpResource` request — so
 * nothing is outstanding before it — `whenStable()` DEADLOCKS if called before
 * the flush, because an unanswered request is itself a pending task, and
 * `HttpTestingController.match()` CONSUMES what it returns, so a helper
 * wrapping it is single-use within a test.
 *
 * THE TESTS THAT MATTER, each a way this page could be wrong while looking fine:
 *
 *   - `sort` must be ABSENT from the request. Sending it silently defeats
 *     relevance ranking elsewhere and here would just quietly change the order;
 *     v11.33 records that nothing errors.
 *   - The category tiles come from REAL categories, so a smaller catalogue
 *     renders fewer tiles rather than inventing department names.
 *   - An empty catalogue is the NORMAL path in development, not an edge case.
 *   - The four sections with no backend must NOT be present — a newsletter box
 *     or a countdown that does nothing is the defect v11.35 removed from the
 *     cart page.
 */
describe('HomePage', () => {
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

  afterEach(() => {
    localStorage.clear();
    // The directive marks <html>; leaking it would arm the hidden rule for the
    // next spec's fixture.
    document.documentElement.classList.remove('ftco-reveal-active');
  });

  interface Options {
    readonly categories?: CategoryNode[];
    readonly products?: ShopProductCard[];
    readonly productsFail?: boolean;
    readonly categoriesFail?: boolean;

    /**
     * Skip `whenStable()`, which DEADLOCKS UNDER FAKE TIMERS.
     *
     * Angular counts a pending timer as a pending task, so with `vi` holding
     * the clock the interval never fires, nothing ever settles, and the test
     * times out after five seconds — which reads as a broken assertion rather
     * than a broken harness. A sibling of v11.33's rule that `whenStable()`
     * deadlocks before an HTTP flush, for the same underlying reason.
     *
     * `detectChanges()` is sufficient here: the responses are flushed
     * synchronously just above, so there is nothing left to wait for.
     */
    readonly withFakeTimers?: boolean;
  }

  /** Opens '/' and answers both requests. Returns the browse request too. */
  async function open(options: Options = {}) {
    const harness = await RouterTestingHarness.create('/');
    app.tick();

    for (const request of http.match((r) => r.url === SHOP.categories)) {
      if (options.categoriesFail) {
        request.flush('', { status: 500, statusText: 'Server Error' });
      } else {
        request.flush(options.categories ?? [category()]);
      }
    }

    const browse = http.match((r) => r.url === SHOP.products);
    for (const request of browse) {
      if (options.productsFail) {
        request.flush('', { status: 500, statusText: 'Server Error' });
      } else {
        request.flush(pageOf(options.products ?? [card()]));
      }
    }

    if (!options.withFakeTimers) {
      await harness.fixture.whenStable();
    }
    harness.detectChanges();

    return {
      browse: browse as TestRequest[],
      dom: harness.routeNativeElement as HTMLElement,
    };
  }

  // ===================================================================
  //  The route, which is the thing this task changed
  // ===================================================================

  /**
   * '/' NO LONGER SERVES A PLACEHOLDER. It had since TASK-121, whose route data
   * named `plannedIn: 'TASK-124'` — and TASK-124 built the SHOP page, so the
   * number pointed at the wrong task as well.
   */
  it('serves the home page at the root, not a placeholder', async () => {
    const { dom } = await open();

    expect(dom.textContent).not.toContain('not built yet');
    expect(dom.querySelector('#home-section')).not.toBeNull();
  });

  // ===================================================================
  //  The hero carousel
  // ===================================================================

  describe('the hero', () => {
    function slides(dom: HTMLElement): HTMLElement[] {
      return Array.from(dom.querySelectorAll<HTMLElement>('[data-slide]'));
    }

    /**
     * EVERY SLIDE IS IN THE DOM, with the inactive ones hidden. The next
     * slide's background image is then already decoded, and a reader without
     * JavaScript sees all of the copy rather than half of it.
     */
    it('renders every slide and hides all but the current one', async () => {
      const { dom } = await open();

      expect(slides(dom).length).toBe(2);
      expect(slides(dom)[0].hidden).toBe(false);
      expect(slides(dom)[1].hidden).toBe(true);
    });

    /**
     * `owl-carousel` IS A STYLE HOOK AND MUST STAY. The template's SCSS nests
     * the whole `&.home-slider` block — including `height: 650px` — inside
     * `.owl-carousel`, so the compiled selector is `.owl-carousel.home-slider`
     * and the class alone matches nothing. Dropping it collapses the hero to
     * zero height, which no text assertion would notice.
     */
    it('keeps the owl-carousel class, which is what the height rule needs', async () => {
      const { dom } = await open();

      const slider = dom.querySelector('.home-slider')!;
      expect(slider.classList.contains('owl-carousel')).toBe(true);
    });

    it('advances when a slide button is clicked', async () => {
      const { dom } = await open();

      const buttons = Array.from(dom.querySelectorAll<HTMLButtonElement>('.home-slider-nav button'));
      expect(buttons.length).toBe(2);

      buttons[1].click();
      app.tick();

      expect(slides(dom)[0].hidden).toBe(true);
      expect(slides(dom)[1].hidden).toBe(false);
      expect(buttons[1].getAttribute('aria-current')).toBe('true');
    });

    /**
     * THE HERO ROTATES ON ITS OWN, AND IT WRAPS — two assertions that need fake
     * timers, and a break probe is why they exist at all.
     *
     * The probe replaced the modulo in `next()` with
     * `Math.min(current + 1, length - 1)` and NOTHING FAILED. Two reasons,
     * found in that order:
     *
     *   1. With two slides the first advance is identical either way — 1 both
     *      times. Only the SECOND diverges, wrapping to 0 against sticking at
     *      1. A one-step test passes on a carousel that freezes.
     *   2. More fundamentally, a second version driven through the dots still
     *      caught nothing, because the dots call `goTo`, which SETS the index.
     *      `next()` is reachable only from the interval, so no amount of
     *      clicking exercises it. Testing the control tested the wrong path.
     *
     * So this advances the clock. Fake timers are installed BEFORE the
     * component is created, or `ngOnInit`'s `setInterval` captures the real one
     * and the advance does nothing — which would be another test that passes
     * without exercising anything.
     */
    it('advances on its own and wraps back to the first slide', async () => {
      vi.useFakeTimers();

      try {
        const { dom } = await open({ withFakeTimers: true });

        expect(slides(dom)[0].hidden).toBe(false);

        vi.advanceTimersByTime(6000);
        app.tick();
        expect(slides(dom)[1].hidden, 'did not advance to the second slide').toBe(false);

        // The step that distinguishes a wrap from a clamp.
        vi.advanceTimersByTime(6000);
        app.tick();
        expect(slides(dom)[0].hidden, 'did not wrap back to the first slide').toBe(false);
        expect(slides(dom)[1].hidden).toBe(true);
      } finally {
        vi.useRealTimers();
      }
    });

    /**
     * REAL BUTTONS, not the template's spans. owl.carousel's dots were
     * `<span>`s with click handlers — unreachable by keyboard and announced as
     * nothing. Asserted on the tag, because a `<span>` with a click handler
     * looks identical in a text assertion.
     */
    it('uses focusable buttons with labels for the slide controls', async () => {
      const { dom } = await open();

      const controls = dom.querySelectorAll('.home-slider-nav button[aria-label]');
      expect(controls.length).toBe(2);
      expect(dom.querySelectorAll('.home-slider-nav span').length).toBe(0);
    });

    it('links the hero to the shop', async () => {
      const { dom } = await open();

      const link = dom.querySelector<HTMLAnchorElement>('.slider-item a.btn-primary')!;
      expect(link.getAttribute('href')).toBe('/shop');
    });
  });

  // ===================================================================
  //  The service blurbs, and the claim that was removed
  // ===================================================================

  describe('the service blurbs', () => {
    /** The only user of `flaticon` in this app — v11.41 had deleted it. */
    it('renders all four flaticon glyphs', async () => {
      const { dom } = await open();

      expect(dom.querySelector('.flaticon-shipped')).not.toBeNull();
      expect(dom.querySelector('.flaticon-diet')).not.toBeNull();
      expect(dom.querySelector('.flaticon-award')).not.toBeNull();
      expect(dom.querySelector('.flaticon-customer-service')).not.toBeNull();
    });

    /**
     * "FREE SHIPPING ON ORDER OVER $100" IS A PROMISE NOTHING IMPLEMENTS.
     * architecture.md defers shipping-service, so no threshold rule exists
     * anywhere — and the dev catalogue is priced in VND, so the figure was in
     * the wrong currency as well.
     */
    it('makes no free-shipping promise and names no dollar threshold', async () => {
      const { dom } = await open();

      const text = dom.textContent ?? '';
      expect(text).not.toContain('Free Shipping');
      expect(text).not.toContain('$100');
    });
  });

  // ===================================================================
  //  The category grid, on real data
  // ===================================================================

  describe('the category grid', () => {
    it('renders one tile per real category, in display order', async () => {
      const { dom } = await open({
        categories: [
          category({ id: 'c2', name: 'Fruit', slug: 'fruit', displayOrder: 1 }),
          category({ id: 'c1', name: 'Greens', slug: 'greens', displayOrder: 0 }),
        ],
      });

      const headings = Array.from(dom.querySelectorAll('.ftco-category h2')).map((node) =>
        node.textContent?.trim(),
      );

      expect(headings).toEqual(['Greens', 'Fruit']);
    });

    /**
     * FEWER CATEGORIES MEANS FEWER TILES. The template hard-coded five names —
     * with "Vegetables" twice, which is the tell that they filled a layout. A
     * grid padded out to five would name departments that do not exist.
     */
    it('renders fewer tiles when the catalogue has fewer categories', async () => {
      const { dom } = await open({ categories: [category()] });

      expect(dom.querySelectorAll('.ftco-category h2').length).toBe(1);
    });

    /** Never more than the five images the layout has. */
    it('renders at most five tiles', async () => {
      const { dom } = await open({
        categories: Array.from({ length: 8 }, (_, index) =>
          category({ id: `c${index}`, name: `Dept ${index}`, slug: `d${index}`, displayOrder: index }),
        ),
      });

      expect(dom.querySelectorAll('.ftco-category h2').length).toBe(5);
    });

    it('links each tile to the shop filtered by that category', async () => {
      const { dom } = await open({ categories: [category({ slug: 'greens' })] });

      const link = dom.querySelector<HTMLAnchorElement>('.ftco-category a')!;
      expect(link.getAttribute('href')).toBe('/shop?category=greens');
    });

    /**
     * `error()`, NOT `!hasValue()`, AND THE `defaultValue` IS WHY.
     * `ShopService.categories` declares `defaultValue: []`, so `hasValue()` is
     * true from the first frame and v11.34's test for a failed resource would
     * report healthy forever on this one.
     */
    it('says so when the categories cannot be loaded', async () => {
      const { dom } = await open({ categoriesFail: true });

      expect(dom.textContent).toContain('departments could not be loaded');
    });
  });

  // ===================================================================
  //  Featured products
  // ===================================================================

  describe('the product grid', () => {
    /**
     * `sort` MUST BE ABSENT — v11.33. `ShopService.browse` picks contextually
     * because the server "could not tell sort=name from sort omitted", and
     * sending one on every request silently defeats relevance ranking. Nothing
     * errors, which is why this needs asserting rather than observing.
     */
    it('asks for four products and sends no sort parameter', async () => {
      const { browse } = await open();

      expect(browse.length).toBe(1);
      expect(browse[0].request.params.get('size')).toBe('4');
      expect(browse[0].request.params.get('page')).toBe('0');
      expect(browse[0].request.params.has('sort')).toBe(false);
      expect(browse[0].request.params.has('q')).toBe(false);
      expect(browse[0].request.params.has('category')).toBe(false);
    });

    it('renders a card per product', async () => {
      const { dom } = await open({
        products: [card({ id: 'a', name: 'Kale', slug: 'kale' }), card({ id: 'b', name: 'Chard', slug: 'chard' })],
      });

      expect(dom.querySelectorAll('.product').length).toBe(2);
      expect(dom.textContent).toContain('Kale');
      expect(dom.textContent).toContain('Chard');
    });

    /**
     * AN EMPTY CATALOGUE IS THE NORMAL PATH IN DEVELOPMENT — v11.33 records one
     * published product, and a product is invisible to the shop until
     * published. So this is the state a developer sees, not an edge case.
     */
    it('explains an empty catalogue rather than rendering an empty grid', async () => {
      const { dom } = await open({ products: [] });

      expect(dom.textContent).toContain('Nothing is in the shop just yet');
      expect(dom.querySelectorAll('.product').length).toBe(0);
    });

    it('says so when the products cannot be loaded', async () => {
      const { dom } = await open({ productsFail: true });

      expect(dom.textContent).toContain('products could not be loaded');
      expect(dom.querySelectorAll('.product').length).toBe(0);
    });

    /** "Featured" is not a catalogue concept, so the page does not claim it. */
    it('does not describe the listing as featured', async () => {
      const { dom } = await open();

      expect(dom.textContent).not.toContain('Featured Products');
    });
  });

  // ===================================================================
  //  The four sections that must NOT be here
  // ===================================================================

  /**
   * v11.35's PRECEDENT, ASSERTED. The cart page's coupon form, shipping
   * estimate and discount lines were removed because nothing stood behind
   * them. These four are the same: a countdown to a time nothing holds, five
   * quotes from invented people when there is no review endpoint, five logos
   * of unrelated companies, and a subscribe box no service accepts.
   *
   * ASSERTED AS ABSENT rather than simply left out, because "we decided not to
   * build it" is exactly the kind of decision a later task reverses by
   * copying the template's markup back in without reading why.
   */
  describe('the sections with no backend', () => {
    it('has no deal-of-the-day countdown', async () => {
      const { dom } = await open();

      expect(dom.querySelector('#timer')).toBeNull();
      expect(dom.textContent).not.toContain('Deal of the day');
    });

    it('has no testimonials, because there is no review endpoint', async () => {
      const { dom } = await open();

      expect(dom.querySelector('.testimony-wrap')).toBeNull();
      expect(dom.querySelector('.testimony-section')).toBeNull();
    });

    it('has no partner logo strip', async () => {
      const { dom } = await open();

      expect(dom.querySelector('.ftco-partner')).toBeNull();
    });

    it('has no newsletter form', async () => {
      const { dom } = await open();

      expect(dom.querySelector('.subscribe-form')).toBeNull();
      expect(dom.textContent).not.toContain('Newsletter');
    });
  });

  // ===================================================================
  //  The reveal, which was the live defect
  // ===================================================================

  /**
   * THE PAGE'S CONTENT MUST BE REVEALABLE. `ScrollReveal` is imported by the
   * component, so it attaches to every `.ftco-animate` here — and if that
   * import were dropped the markup would still render, every text assertion
   * above would still pass, and the sections would be invisible. Which is
   * precisely what happened to nine other pages for four tasks.
   *
   * ASSERTED VIA THE FALLBACK, AND THAT IS THE RIGHT ASSERTION HERE. jsdom has
   * no IntersectionObserver, so the directive reveals immediately and
   * deliberately does NOT mark the document — marking it would arm the hidden
   * rule with nothing able to disarm it. A first version of this test expected
   * `ftco-reveal-active` on <html> and failed, which is the directive behaving
   * correctly rather than a bug.
   *
   * So this asserts `ftco-animated` on every one of them: it proves the
   * directive attached, which is the thing that breaks if the import is
   * dropped, and it does not depend on the observing path.
   * `scroll-reveal.spec.ts` stubs an observer and covers that half.
   */
  it('attaches the reveal to every one of its own sections', async () => {
    const { dom } = await open();

    const animated = Array.from(dom.querySelectorAll('.ftco-animate'));
    expect(animated.length).toBeGreaterThan(0);

    for (const element of animated) {
      expect(
        element.classList.contains('ftco-animated'),
        `${element.className} was never revealed`,
      ).toBe(true);
    }
  });
});
