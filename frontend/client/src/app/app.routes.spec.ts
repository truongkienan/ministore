import { TestBed } from '@angular/core/testing';
import { Route, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { routes } from './app.routes';
import { appConfig } from './app.config';
import { SessionStore } from './core/session.store';
import { PlaceholderPage } from './pages/placeholder-page';

/**
 * Every route in the table, parent and child alike — TASK-123 restructured
 * what TASK-121 could treat as a flat list.
 *
 * THE GUARDED GROUP IS A ROUTE WITH NO COMPONENT, NO TITLE AND NO DATA, which
 * is exactly what a componentless grouping route is. Four of TASK-121's
 * assertions failed when it arrived and all four were right to: they walked
 * `routes` flat and demanded a loader of everything they found. The fix is to
 * walk the tree and hold grouping routes to a different standard, not to
 * loosen the standard for pages.
 */
const group = routes.find((route) => route.children !== undefined);

/**
 * A REDIRECT IS NOT A PAGE EITHER, and excluding it follows the same rule as
 * the grouping route above rather than loosening anything.
 *
 * TASK-129 added `checkout/paypal/cancel`, which redirects to `checkout`. It
 * has no loader, no title and no data, because it renders nothing — a shopper
 * who backs out at PayPal has an unpaid order and belongs on the page where
 * they can finish it, not on one explaining what happened.
 *
 * Three of these assertions failed when it arrived, exactly as four failed
 * for the grouping route in TASK-121, and for the same reason: they walked
 * every entry and demanded a page's properties of all of them.
 */
const isPage = (route: Route): boolean =>
  route.children === undefined && route.redirectTo === undefined;

const pages: Route[] = [
  ...routes.filter(isPage),
  ...(group?.children ?? []).filter(isPage),
];

describe('app routes', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });
  });

  afterEach(() => localStorage.clear());

  it('finds the routes it depends on, rather than passing vacuously', () => {
    expect(routes.length).toBeGreaterThan(5);
    expect(group, 'the guarded group was not found').toBeDefined();
    /*
     * EIGHT SINCE TASK-132: the five original signed-in pages, PayPal's
     * return page and cancel redirect (TASK-129), and the notifications page.
     * All are behind the guard — a capture acts on the shopper's behalf, and
     * notifications are the shopper's own messages.
     */
    expect(group?.children?.length).toBe(8);
    /*
     * SIXTEEN PAGES FROM SEVENTEEN ENTRIES. TASK-129 added two routes of
     * which only one is a page — the cancel route redirects and renders
     * nothing, so `isPage` excludes it — and TASK-132 added the
     * notifications page.
     */
    expect(pages.length).toBe(16);
  });

  /**
   * THE REGRESSION THIS GUARDS IS INVISIBLE. Writing `component: SomePage` on
   * a new route compiles, runs, and passes every other test in this file — it
   * just quietly returns that page to the initial bundle. The dashboard
   * reached 652 kB against a 500 kB budget that way before TASK-146 noticed.
   */
  it('loads every page lazily, with no eager component', () => {
    for (const route of pages) {
      expect(route.component, `route "${route.path}" is eagerly loaded`).toBeUndefined();
      expect(route.loadComponent, `route "${route.path}" has no loader`).toBeDefined();
    }
  });

  /** The grouping route renders nothing itself — that is what makes it one. */
  it('keeps the guarded group componentless', () => {
    expect(group?.component).toBeUndefined();
    expect(group?.loadComponent).toBeUndefined();
    expect(group?.canActivate?.length).toBe(1);
  });

  /** Angular matches in declaration order, so anything after '**' is dead. */
  it('declares the wildcard last', () => {
    expect(routes.at(-1)?.path).toBe('**');
    expect(routes.filter((route) => route.path === '**')).toHaveLength(1);
  });

  /**
   * `data.title` ON EVERY PAGE; `data.plannedIn` ONLY ON THE ONES STILL SERVED
   * BY A PLACEHOLDER — narrowed by TASK-206, which built the first real page to
   * replace one.
   *
   * `plannedIn` is the placeholder's own copy: it renders "planned in TASK-nnn"
   * so a visitor to an unbuilt route sees which task owns it. A built page has
   * nothing to plan, and demanding the field of every route would have meant
   * either carrying a stale task number forever or failing this test on every
   * page that gets built — which is what it did.
   *
   * THE NARROWING IS BY RESOLVING THE COMPONENT, not by a list and not by
   * comparing loader identity. `app.routes.ts` keeps its placeholder loader as a
   * module-private const, so identity is not even reachable from here — and
   * awaiting the loader is better regardless: it asserts which component the
   * route actually yields, so a route that writes its own inline
   * `import('./pages/placeholder-page')` is still recognised. Enumerating which
   * routes are still placeholders would need editing every time one is
   * replaced, and the edit that gets forgotten is the one that makes the test
   * vacuous.
   */
  it('gives every page a title, and every placeholder the task that owns it', async () => {
    for (const route of pages) {
      const data = route.data as { title?: string; plannedIn?: string } | undefined;

      expect(data?.title, `route "${route.path}" has no data.title`).toBeTruthy();

      const loaded = await (route.loadComponent as () => Promise<unknown> | unknown)();

      if (loaded === PlaceholderPage) {
        expect(
          data?.plannedIn,
          `placeholder route "${route.path}" has no data.plannedIn`,
        ).toBeTruthy();
      } else {
        expect(
          data?.plannedIn,
          `built route "${route.path}" still carries data.plannedIn`,
        ).toBeUndefined();
      }
    }
  });

  /**
   * Every template page had its own <title>. A SPA keeps whatever index.html
   * set unless each route says otherwise, so a missing `title` means the tab
   * silently reads "Vegefoods" on that page.
   */
  it('names every page for the browser tab', () => {
    for (const route of pages) {
      expect(route.title, `route "${route.path}" sets no document title`).toBeTruthy();
    }
  });

  /**
   * BOTH HALVES ARE LOAD-BEARING TOGETHER — TASK-123.
   *
   * The guarded group's path is '' with no pathMatch, so it PREFIX-matches
   * every URL. That is harmless only because home is also '' but pinned to
   * 'full' and declared FIRST. Drop either and '/' begins matching the group,
   * which has no '' child, so the router backtracks — and on a signed-out
   * visitor it runs customerGuard on the way, redirecting the home page to
   * /login. The dashboard's ShellLayout route records the same hazard.
   */
  it('keeps home pinned to a full match and ahead of the guarded group', () => {
    const home = routes.find((route) => route.path === '' && route.children === undefined);

    expect(home?.pathMatch).toBe('full');
    expect(routes.indexOf(home!)).toBeLessThan(routes.indexOf(group!));
  });
});

/**
 * WHICH ROUTES ARE PROTECTED, ASSERTED AS AN EXACT SET — TASK-123.
 *
 * This is the test that catches a future task adding a page to the wrong
 * group. Putting /shop inside the guard would hide the shop from every
 * anonymous visitor — a catastrophe for a storefront that no other test here
 * would notice, because the shop page itself would work perfectly for anyone
 * signed in. Putting /account outside it would leave the account page open.
 *
 * The task names account, checkout, orders and wishlist. orders/:id is in as
 * well: a guard on the list and not the detail leaves a bookmarked order page
 * readable by anyone holding the id.
 */
describe('the protected set', () => {
  it('guards exactly the signed-in routes', () => {
    /*
     * TASK-129's TWO PAYPAL ROUTES ARE INSIDE THE GUARD, DELIBERATELY.
     *
     * The return page captures a payment, which is a request made on the
     * shopper's behalf — it must not be reachable by someone who is not
     * signed in. The server would refuse the capture anyway, since the
     * endpoint authorizes by ownership, but a signed-out visitor landing
     * there would see "we could not confirm your payment" rather than a
     * login prompt, which is the wrong thing to tell them.
     */
    expect((group?.children ?? []).map((child) => child.path).sort()).toEqual([
      'account',
      'checkout',
      'checkout/paypal/cancel',
      'checkout/paypal/return',
      'notifications',
      'orders',
      'orders/:id',
      'wishlist',
    ]);
  });

  it('leaves the storefront and the auth pages open', () => {
    const open = routes
      .filter((route) => route.children === undefined)
      .map((route) => route.path)
      .sort();

    expect(open).toEqual([
      '',
      '**',
      'about',
      'cart',
      'contact',
      'login',
      'product/:slug',
      'register',
      'shop',
    ]);
  });

  /**
   * /cart IS DELIBERATELY PUBLIC. A shopper fills a basket before they have an
   * account — that is the whole funnel — and cart-service keys an anonymous
   * cart without a customer id. Guarding it would demand a sign-in before the
   * shopper has any reason to want one. /checkout is where the session starts
   * to matter, and /checkout is guarded.
   */
  it('keeps the cart reachable without a session', () => {
    expect((group?.children ?? []).map((child) => child.path)).not.toContain('cart');
  });
});

describe('route data reaching the page', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });
  });

  afterEach(() => localStorage.clear());

  /**
   * THE EXAMPLE MUST BE A ROUTE THAT IS PUBLIC *AND* STILL A PLACEHOLDER, and
   * getting there took two corrections. It pointed at /cart until TASK-126
   * built it, exactly as it had pointed at /product/:slug until TASK-125.
   * Retargeting it at /wishlist then failed differently and instructively —
   * that route is inside the guarded group, so an unauthenticated harness is
   * redirected to /login and the assertion saw "Sign in".
   *
   * AND IT MOVED A FOURTH TIME, which this comment confidently ruled out.
   * It said "/about is the stable choice: public, and a placeholder whose
   * plannedIn records that NO Phase 12 task owns it, so nothing is going to
   * replace it" — and TASK-211 replaced it, because five navigation links
   * pointed at that placeholder and finishing TASK-121's own links was not
   * new scope.
   *
   * THE WILDCARD IS THE ACTUALLY STABLE CHOICE, and the difference is the
   * reason rather than the luck. Every previous target was a placeholder
   * because no task had got to it yet — a temporary state, which is exactly
   * what kept moving. `**` renders the placeholder because being the 404 IS
   * its permanent job; there is no task that could replace it, because a
   * storefront needs a page for a wrong URL.
   *
   * The assertion is the same property: `withComponentInputBinding()` is
   * load-bearing (v11.30), and without it `data` never reaches the page's
   * `input.required()` and it fails at runtime.
   */
  it('feeds route data into the placeholder inputs', async () => {
    const harness = await RouterTestingHarness.create('/no-such-page');
    const dom = harness.routeNativeElement as HTMLElement;

    expect(dom.querySelector('h1.bread')?.textContent?.trim()).toBe('Page not found');
    expect(dom.textContent).toContain('this is the 404');
  });

  /**
   * A parameterised route resolves and renders like any other.
   *
   * IT NO LONGER ASSERTS THE PLACEHOLDER. TASK-125 replaced /product/:slug
   * with the real page, so the old assertion on "TASK-125 replaces it"
   * correctly failed — the plannedIn text is gone because the plan happened.
   * What is still worth holding is that the route resolves and the page
   * mounts; the page's own behaviour is product-page.spec.ts's business.
   */
  it('renders a route with a parameter', async () => {
    const harness = await RouterTestingHarness.create('/product/anything');
    const dom = harness.routeNativeElement as HTMLElement;

    expect(dom.querySelector('h1.bread')).toBeTruthy();
    expect(dom.querySelector('app-placeholder-page')).toBeNull();
  });

  /**
   * The wildcard is reached rather than erroring, and says what it is. An
   * unmatched URL in a SPA is otherwise a blank shell with the navigation
   * still drawn, which looks like a loading state that never finishes.
   */
  it('answers an unknown URL with the 404 page', async () => {
    const harness = await RouterTestingHarness.create('/no-such-page');
    const dom = harness.routeNativeElement as HTMLElement;

    expect(dom.querySelector('h1.bread')?.textContent?.trim()).toBe('Page not found');
  });

  /**
   * The background band is the template's own, and the asset path is the one
   * angular.json actually serves. `assets/images/...` would compile, render,
   * and show a band with no background while logging nothing.
   */
  it('points the heading band at the served image path', async () => {
    const harness = await RouterTestingHarness.create('/shop');
    const band = (harness.routeNativeElement as HTMLElement).querySelector<HTMLElement>(
      '.hero-bread',
    )!;

    expect(band.style.backgroundImage).toContain('images/bg_1.jpg');
    expect(band.style.backgroundImage).not.toContain('assets/images');
  });
});

/**
 * That the destinations the shell links to are real — TASK-121, split by
 * TASK-123 because four of them now require a session.
 *
 * A routerLink pointing at a path with no route does not error: it navigates,
 * the wildcard matches, and the shopper lands on a 404 that looks deliberate.
 */
describe('shell destinations', () => {
  const open = ['/', '/shop', '/cart', '/about', '/contact', '/login', '/register'];
  const guarded = ['/wishlist', '/checkout', '/orders', '/account'];

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });
  });

  afterEach(() => localStorage.clear());

  function matched(router: Router): string | undefined {
    return router.routerState.snapshot.root.firstChild?.routeConfig?.path;
  }

  it('resolves every public destination to its own route', async () => {
    const router = TestBed.inject(Router);

    for (const url of open) {
      await router.navigateByUrl(url);

      expect(matched(router), `${url} fell through to the wildcard`).not.toBe('**');
      expect(router.url, `${url} did not stay put`).toBe(url);
    }
  });

  /**
   * THE EXPECTED RESULT'S FIRST HALF: "an anonymous visitor is redirected away
   * from protected routes". Asserted on the resulting URL rather than on a
   * boolean, and with the returnUrl checked, because a redirect that loses the
   * destination still looks like a working redirect.
   */
  it('redirects an anonymous visitor away from every protected destination', async () => {
    const router = TestBed.inject(Router);

    for (const url of guarded) {
      await router.navigateByUrl(url);

      expect(router.url.startsWith('/login'), `${url} was not guarded`).toBe(true);
      expect(router.url, `${url} lost its returnUrl`).toContain(
        `returnUrl=${encodeURIComponent(url)}`,
      );
    }
  });

  /** And with a session, the same URLs resolve to themselves. */
  it('lets a signed-in shopper reach every protected destination', async () => {
    const router = TestBed.inject(Router);
    TestBed.inject(SessionStore).setAccessToken('a-live-token', 900);

    for (const url of guarded) {
      await router.navigateByUrl(url);

      expect(router.url, `${url} was refused to a signed-in shopper`).toBe(url);
      expect(matched(router)).not.toBe('**');
    }
  });

  /**
   * Proves the public check above can fail. Without this, a bug making every
   * URL resolve to something would leave that test green and meaningless.
   */
  it('does fall through for a path that has no route', async () => {
    const router = TestBed.inject(Router);

    await router.navigateByUrl('/definitely-not-a-route');

    expect(matched(router)).toBe('**');
  });
});
