import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { routes } from './app.routes';
import { appConfig } from './app.config';

/**
 * The route table's invariants — TASK-121.
 *
 * THESE PROVIDERS ARE THE APPLICATION'S OWN, not a reconstruction, and that is
 * the point of importing appConfig rather than calling provideRouter here. A
 * spec that declared `provideRouter(routes, withComponentInputBinding())`
 * itself would keep passing after app.config.ts dropped the feature — it would
 * be testing its own setup. Taking the real providers means the test fails if
 * the application is misconfigured, which is the only version worth having.
 */
describe('app routes', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [...appConfig.providers] });
  });

  it('finds the routes it depends on, rather than passing vacuously', () => {
    expect(routes.length).toBeGreaterThan(10);
  });

  /**
   * THE REGRESSION THIS GUARDS IS INVISIBLE. Writing `component: SomePage` on
   * a new route compiles, runs, and passes every other test in this file — it
   * just quietly returns that page to the initial bundle, and the budget
   * warning appears only once enough of them accumulate. The dashboard reached
   * 652 kB against a 500 kB budget that way before TASK-146 noticed.
   */
  it('loads every page lazily, with no eager component', () => {
    for (const route of routes) {
      expect(route.component, `route "${route.path}" is eagerly loaded`).toBeUndefined();
      expect(route.loadComponent, `route "${route.path}" has no loader`).toBeDefined();
    }
  });

  /** Angular matches in declaration order, so anything after '**' is dead. */
  it('declares the wildcard last', () => {
    expect(routes.at(-1)?.path).toBe('**');
    expect(routes.filter((route) => route.path === '**')).toHaveLength(1);
  });

  /**
   * Both are required inputs on PlaceholderPage. A route missing either one
   * fails at runtime when a user reaches it, not at build time — so the table
   * is checked here instead.
   */
  it('gives every route the data the placeholder requires', () => {
    for (const route of routes) {
      const data = route.data as { title?: string; plannedIn?: string } | undefined;

      expect(data?.title, `route "${route.path}" has no data.title`).toBeTruthy();
      expect(data?.plannedIn, `route "${route.path}" has no data.plannedIn`).toBeTruthy();
    }
  });

  /**
   * Every template page had its own <title>. A SPA keeps whatever index.html
   * set unless each route says otherwise, so a missing `title` means the tab
   * silently reads "Vegefoods" on that page — nothing looks broken, which is
   * why it needs a test rather than a glance.
   */
  it('names every route for the browser tab', () => {
    for (const route of routes) {
      expect(route.title, `route "${route.path}" sets no document title`).toBeTruthy();
    }
  });

  /**
   * '' MUST NOT PREFIX-MATCH. Today a childless '' route fails over correctly
   * on its own, because a route left with unconsumed segments does not match.
   * This asserts the explicit form, which is what keeps it correct if the
   * route ever gains children — the case the dashboard's ShellLayout records,
   * where a bare '' swallowed /login.
   */
  it('pins the home route to a full match', () => {
    const home = routes.find((route) => route.path === '');

    expect(home).toBeDefined();
    expect(home?.pathMatch).toBe('full');
  });
});

/**
 * THE TEST FOR withComponentInputBinding — TASK-121.
 *
 * PlaceholderPage takes `title` and `plannedIn` as input.required(), fed from
 * route `data`. Without that router feature the data never arrives, the
 * required inputs stay unset, and the page throws when a user opens it. The
 * wiring looks correct in app.routes.ts and in placeholder-page.ts
 * independently; only rendering a real route through the real providers shows
 * whether it connects.
 */
describe('route data reaching the page', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [...appConfig.providers] });
  });

  it('feeds route data into the placeholder inputs', async () => {
    const harness = await RouterTestingHarness.create('/cart');
    const dom = harness.routeNativeElement as HTMLElement;

    expect(dom.querySelector('h1.bread')?.textContent?.trim()).toBe('My cart');
    expect(dom.textContent).toContain('TASK-126');
  });

  /** A parameterised route resolves and renders like any other. */
  it('renders a route with a parameter', async () => {
    const harness = await RouterTestingHarness.create('/product/anything');
    const dom = harness.routeNativeElement as HTMLElement;

    expect(dom.querySelector('h1.bread')?.textContent?.trim()).toBe('Product');
    expect(dom.textContent).toContain('TASK-125');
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
   * and show a band with no background while logging nothing — see v11.28 on
   * the output mapping.
   */
  it('points the heading band at the served image path', async () => {
    const harness = await RouterTestingHarness.create('/shop');
    const band = (harness.routeNativeElement as HTMLElement).querySelector<HTMLElement>('.hero-bread')!;

    expect(band.style.backgroundImage).toContain('images/bg_1.jpg');
    expect(band.style.backgroundImage).not.toContain('assets/images');
  });
});

/**
 * That the destinations the shell links to are real — TASK-121.
 *
 * A routerLink pointing at a path with no route does not error: it navigates,
 * the wildcard matches, and the user lands on a 404 that looks deliberate. The
 * paths here are checked against the router itself rather than read back out
 * of the route table, so a typo in either file shows up as a mismatch.
 */
describe('shell destinations', () => {
  const linked = [
    '/',
    '/shop',
    '/wishlist',
    '/cart',
    '/checkout',
    '/about',
    '/contact',
    '/orders',
    '/account',
    '/login',
    '/register',
  ];

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [...appConfig.providers] });
  });

  it('resolves each one to a real route rather than the 404', async () => {
    const router = TestBed.inject(Router);

    for (const url of linked) {
      await router.navigateByUrl(url);
      const matched = router.routerState.snapshot.root.firstChild?.routeConfig?.path;

      expect(matched, `${url} fell through to the wildcard`).not.toBe('**');
      expect(matched, `${url} matched nothing at all`).toBeDefined();
    }
  });

  /**
   * Proves the check above can fail. Without this, a bug that made every URL
   * resolve to something would leave the previous test green and meaningless.
   */
  it('does fall through for a path that has no route', async () => {
    const router = TestBed.inject(Router);

    await router.navigateByUrl('/definitely-not-a-route');

    expect(router.routerState.snapshot.root.firstChild?.routeConfig?.path).toBe('**');
  });
});
