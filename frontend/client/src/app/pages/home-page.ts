import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { httpResource } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { SHOP } from '../core/api.config';
import { ShopService, buildBrowseParams } from '../core/shop.service';
import { CategoryNode, PageResponse, ShopProductCard } from '../core/shop.types';
import { ProductCard } from '../shared/product-card';
import { ScrollReveal } from '../shared/scroll-reveal';

/** One hero slide. The template ships two, with its own copy and photography. */
export interface Slide {
  readonly image: string;
  readonly heading: string;
  readonly subheading: string;
}

/** A category tile: a real category, behind one of the template's five images. */
export interface CategoryTile {
  readonly name: string;
  readonly slug: string;
  readonly description: string;
  readonly image: string;
}

const SLIDES: readonly Slide[] = [
  {
    image: 'images/bg_1.jpg',
    heading: 'We serve fresh vegetables & fruits',
    subheading: 'We deliver organic vegetables & fruits',
  },
  {
    image: 'images/bg_2.jpg',
    heading: '100% fresh & organic foods',
    subheading: 'We deliver organic vegetables & fruits',
  },
];

/**
 * The five images the template's category grid is built around, in the order
 * its layout places them. Assigned to real categories BY POSITION — see
 * `tiles` below for why that is honest rather than arbitrary.
 */
const TILE_IMAGES: readonly string[] = [
  'images/category.jpg',
  'images/category-1.jpg',
  'images/category-2.jpg',
  'images/category-3.jpg',
  'images/category-4.jpg',
];

/** How long each hero slide is shown. */
const SLIDE_INTERVAL_MS = 6000;

/**
 * The storefront's front door — TASK-206.
 *
 * THE CLIENT HAD NO HOME PAGE AND NO TASK BUILT ONE. TASK-117 mapped the
 * template's `index.html` to `/`, TASK-121 created that route with
 * `plannedIn: 'TASK-124'`, and TASK-124 built the SHOP page — so `/` has served
 * `PlaceholderPage` since Phase 12 began. Found by TASK-133 while auditing icon
 * declarations (v11.41) and recorded as this task by v11.42. The route's
 * `plannedIn` is corrected here, because it named a task that built something
 * else.
 *
 * ---------------------------------------------------------------------------
 * FOUR OF THE TEMPLATE'S EIGHT SECTIONS ARE NOT BUILT, and each has a backend
 * reason rather than a difficulty one. This follows v11.35's precedent exactly:
 * the cart template's coupon form, shipping estimate and discount lines were
 * removed because nothing stood behind them, and building them would have
 * decided an architectural question from a frontend task.
 *
 *   1. DEAL OF THE DAY, with its days/hours/minutes/seconds countdown.
 *      `architecture.md` defers `promotion-service`, and v11.35 names "coupon
 *      codes" as that service's reversal trigger — so a timed offer is the same
 *      question. Nothing anywhere holds an offer END TIME, so the countdown
 *      would count down to a moment this app invented. A product's
 *      `compareAtPrice` is real and `ProductCard` already renders the strike
 *      through, so genuine discounts are not lost; what is missing is the
 *      deadline, which is the whole premise of the section.
 *
 *   2. THE TESTIMONIAL CAROUSEL, five quotes with photographs. The shop API has
 *      exactly three endpoints — `/categories`, `/products/{slug}`,
 *      `/products` — and NO review listing; reviews exist only as
 *      `averageRating` and `reviewCount` aggregates on a product. So there is
 *      no way to show a real customer saying anything. The template's five are
 *      invented quotes attributed to invented people, and rendering them on a
 *      storefront presents fabricated reviews as genuine. This is the clearest
 *      of the four: the coupon form merely did not work, where this would
 *      assert that named people said things they did not.
 *
 *   3. THE PARTNER LOGO STRIP. Five logos of companies with no relationship to
 *      this store. A marginal call, and recorded as such — unlike the hero and
 *      category photography, which is scenery, a partner row depicts named
 *      third parties, and it costs five image requests to do it.
 *
 *   4. THE NEWSLETTER SUBSCRIBE FORM. No service accepts a subscription — a
 *      search across all eleven returns nothing — and `notification-service`
 *      exists but is unwired, TASK-113 through TASK-116 chaining behind Q-007.
 *      Identical in shape to the coupon form: a text box and a Subscribe button
 *      that would silently do nothing.
 *
 * WHAT IS BUILT: the hero carousel, the four service blurbs (which needed
 * `flaticon` restored — v11.41 had deleted it as unused and this page is its
 * only user), the category grid on REAL categories, the featured products on
 * REAL catalogue data, and the scroll-reveal fade.
 *
 * ---------------------------------------------------------------------------
 * AND THE SCROLL-REVEAL TURNED OUT TO BE A LIVE DEFECT RATHER THAN A FEATURE.
 * `.ftco-animate` compiles to `opacity: 0; visibility: hidden` and nothing in
 * this app ever removed it, so fourteen elements across nine shipped pages have
 * been invisible. See `ScrollReveal`, which fixes all of them, and `styles.scss`
 * for why the hidden state is now the one that needs a working mechanism.
 *
 * ---------------------------------------------------------------------------
 * TWO PIECES OF THE TEMPLATE'S COPY ARE CHANGED, and only two.
 * The service blurb read "Free Shipping / On order over $100". That is a
 * specific commercial promise with nothing behind it — `architecture.md` defers
 * `shipping-service`, so no threshold rule exists anywhere — and the currency
 * is wrong besides, the dev catalogue being priced in VND (v11.33). The rest of
 * the template's puffery is left alone: "Quality Products" promises nothing in
 * particular, which is the difference.
 */
@Component({
  selector: 'app-home-page',
  imports: [ProductCard, RouterLink, ScrollReveal],
  templateUrl: './home-page.html',
})
export class HomePage implements OnInit, OnDestroy {
  private readonly shop = inject(ShopService);

  /** A signal rather than the bare constant, so the template reads uniformly
   * — every other binding on this page is a call. */
  protected readonly slides = signal(SLIDES);
  protected readonly slide = signal(0);

  /**
   * The featured grid — FOUR PRODUCTS, SORT OMITTED.
   *
   * An `httpResource` rather than a subscription in ngOnInit, which is this
   * app's established idiom: `shop-page.ts` does the same, and the resource
   * carries its own loading and error state instead of three hand-kept signals.
   *
   * `sort` IS NOT SENT, and v11.33 is emphatic about why: `buildBrowseParams`
   * omits it when null because the server "could not tell sort=name from sort
   * omitted", and sending one on every request silently defeats relevance
   * ranking. There is no query here, so omitting it takes the server's own
   * browsing default.
   *
   * "FEATURED" IS NOT A CATALOGUE CONCEPT. Nothing marks a product as featured
   * and no endpoint offers it, so this is the first page of the ordinary
   * listing — an honest reading of the heading's "Our Products". Inventing a
   * featured flag would be a schema decision made from a frontend task.
   */
  protected readonly products = httpResource<PageResponse<ShopProductCard>>(() => ({
    url: SHOP.products,
    params: buildBrowseParams({
      q: null,
      category: null,
      sort: null,
      minPrice: null,
      maxPrice: null,
      page: 0,
      size: 4,
    }),
  }));

  /**
   * `hasValue()` BEFORE `value()`, ALWAYS — v11.34, and a latent crash TASK-125
   * found in `shop-page.ts`. Angular's own docblock says reading `value()` on an
   * errored resource THROWS, and `?.` cannot save you: the throw happens before
   * the optional chain is reached.
   */
  protected readonly featured = computed<readonly ShopProductCard[]>(() =>
    this.products.hasValue() ? this.products.value().content : [],
  );

  protected readonly loadingFeatured = computed(() => this.products.isLoading());
  protected readonly featuredFailed = computed(() => this.products.error() !== undefined);

  private timer: ReturnType<typeof setInterval> | null = null;

  /**
   * The category grid, from the REAL top-level categories.
   *
   * THE TEMPLATE HARD-CODED FIVE NAMES — Vegetables, Fruits, Vegetables again,
   * Juices, Dried — and two of those are the same word, which is a clue that
   * they were chosen to fill a layout rather than to describe a catalogue. The
   * grid has five slots; this fills them from `ShopService.categories` and
   * renders FEWER tiles when there are fewer categories, rather than inventing
   * names to fill the space.
   *
   * TOP-LEVEL ONLY, which is complete coverage rather than a compromise, and
   * `shop.types.ts` records why: the server filters by `findSubtreeIdsBySlug`,
   * so choosing a parent already includes everything beneath it.
   *
   * IMAGES BY POSITION, because the catalogue has no image for a category —
   * `CategoryNode` carries id, name, slug, description and displayOrder, and
   * nothing else. So the template's five photographs are scenery assigned in
   * order, and the modulo means a sixth category reuses the first image rather
   * than rendering a tile with no background at all.
   */
  protected readonly tiles = computed<readonly CategoryTile[]>(() =>
    [...this.shop.categories.value()]
      .sort((left, right) => left.displayOrder - right.displayOrder)
      .slice(0, TILE_IMAGES.length)
      .map((category: CategoryNode, index) => ({
        name: category.name,
        slug: category.slug,
        description: category.description,
        image: TILE_IMAGES[index % TILE_IMAGES.length],
      })),
  );

  /**
   * `error()`, NOT `!hasValue()`, AND THE DIFFERENCE IS THE `defaultValue`.
   *
   * `ShopService.categories` is declared with `defaultValue: []` so templates
   * can iterate before the response arrives. That also means `value()` never
   * throws and `hasValue()` is true from the first frame — so the v11.34 test
   * for a failed resource does not apply to this one and would report healthy
   * forever. The default is why `tiles` above can read `value()` directly, and
   * the same reason this has to ask a different question.
   */
  protected readonly categoriesFailed = computed(
    () => this.shop.categories.error() !== undefined,
  );

  ngOnInit(): void {
    /*
     * THE CAROUSEL ADVANCES ON A TIMER AND STOPS ON DESTROY. An interval left
     * running after navigation keeps a signal write alive against a destroyed
     * component — which Angular tolerates and which leaks one timer per visit.
     */
    this.timer = setInterval(() => this.next(), SLIDE_INTERVAL_MS);
  }

  ngOnDestroy(): void {
    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  /** Wraps, so the last slide advances to the first rather than stopping. */
  protected next(): void {
    this.slide.update((current) => (current + 1) % this.slides().length);
  }

  /**
   * Jumping to a slide RESTARTS the timer rather than leaving it running.
   *
   * Without this, clicking a dot a moment before the interval fires shows the
   * chosen slide for a fraction of a second and then moves on — which reads as
   * the control being broken.
   */
  protected goTo(index: number): void {
    this.slide.set(index);

    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = setInterval(() => this.next(), SLIDE_INTERVAL_MS);
    }
  }
}
