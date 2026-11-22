import { Routes } from '@angular/router';

/**
 * The storefront's routes — TASK-121.
 *
 * EVERY ROUTE IS loadComponent, NOT component. This task's description asks
 * for "lazy-loaded modules"; Angular 22 standalone has no NgModules, so there
 * is nothing to split into and the equivalent is a per-route loader. TASK-146
 * reached the same place in the dashboard, and api.config.spec.ts enforces it
 * there because the regression is INVISIBLE: writing `component: SomePage`
 * compiles, runs and passes every other test, while quietly returning that
 * page to the initial bundle. app.routes.spec.ts enforces it here for the same
 * reason.
 *
 * ONE PLACEHOLDER SERVES ALL FOURTEEN, so the build reports ONE lazy chunk
 * rather than fourteen. That is expected rather than a shortfall: this task
 * proves the mechanism, and the per-page chunks appear as TASK-122 onwards
 * replace the placeholder. Saying so beats implying fourteen bundles exist.
 *
 * `title` IS NOT DECORATION. Every one of the template's pages had its own
 * <title>; a single-page application keeps whatever index.html set unless told
 * otherwise, so without this the browser tab would read "Vegefoods" on all
 * fourteen routes — a regression routing introduces, which nobody notices for
 * months because nothing is visibly broken. provideRouter supplies the default
 * TitleStrategy that applies it.
 *
 * PATHS COME FROM TASK-117's RECORDED MAPPING rather than invention (v11.26):
 * index -> '', shop -> /shop, product-single -> /product/:slug, cart -> /cart,
 * wishlist -> /wishlist, checkout -> /checkout.
 *
 * SEARCH IS NOT A ROUTE. TASK-117 mapped it onto /shop with query parameters,
 * so TASK-124 gets searching and category filtering with no route of its own.
 *
 * NO GUARD HERE. TASK-123 owns the guard protecting account, checkout, orders
 * and wishlist, and v11.17's lesson is that it belongs on ONE parent rather
 * than on each child: Angular runs a parent's canActivate before resolving
 * children, so one declaration covers routes added later, whereas per-child
 * guards are the version where someone adds a page, forgets the guard, and the
 * page is simply open.
 *
 * `about` AND `contact` HAVE ROUTES HERE AND NO OWNING TASK. TASK-117 recorded
 * that gap (v11.26) and this task's "static pages" clause is why the routes
 * land now; their `plannedIn` says so rather than naming a plausible number.
 */
const placeholder = () => import('./pages/placeholder-page').then((m) => m.PlaceholderPage);

export const routes: Routes = [
  /*
   * pathMatch: 'full' is belt-and-braces TODAY and load-bearing TOMORROW, and
   * it is worth being precise about which. A childless '' route under the
   * default prefix match consumes no segments and still has to account for the
   * whole URL, so /shop already fails over to the next candidate without this.
   * It becomes essential the moment this route gains children — the
   * dashboard's ShellLayout route records exactly that case, where a bare ''
   * would otherwise swallow /login.
   */
  {
    path: '',
    pathMatch: 'full',
    loadComponent: placeholder,
    title: 'Vegefoods — fresh produce delivered',
    data: { title: 'Home', plannedIn: 'TASK-124' },
  },
  {
    path: 'shop',
    loadComponent: placeholder,
    title: 'Shop — Vegefoods',
    data: { title: 'Products', plannedIn: 'TASK-124' },
  },
  {
    path: 'product/:slug',
    loadComponent: placeholder,
    title: 'Product — Vegefoods',
    data: { title: 'Product', plannedIn: 'TASK-125' },
  },
  {
    path: 'cart',
    loadComponent: placeholder,
    title: 'Cart — Vegefoods',
    data: { title: 'My cart', plannedIn: 'TASK-126' },
  },
  {
    path: 'wishlist',
    loadComponent: placeholder,
    title: 'Wishlist — Vegefoods',
    data: { title: 'My wishlist', plannedIn: 'TASK-127' },
  },
  {
    path: 'checkout',
    loadComponent: placeholder,
    title: 'Checkout — Vegefoods',
    data: { title: 'Checkout', plannedIn: 'TASK-128' },
  },

  /*
   * 'orders' DOES NOT SWALLOW '/orders/123'. A childless route left with
   * unconsumed segments fails to match and the router backtracks to the next
   * candidate, so declaration order between these two is not load-bearing.
   * The wildcard is the one that must stay last.
   */
  {
    path: 'orders',
    loadComponent: placeholder,
    title: 'My orders — Vegefoods',
    data: { title: 'My orders', plannedIn: 'TASK-130' },
  },
  {
    path: 'orders/:id',
    loadComponent: placeholder,
    title: 'Order — Vegefoods',
    data: { title: 'Order detail', plannedIn: 'TASK-130' },
  },
  {
    path: 'account',
    loadComponent: placeholder,
    title: 'My account — Vegefoods',
    data: { title: 'My account', plannedIn: 'TASK-131' },
  },

  /*
   * NOT IN THIS TASK'S DESCRIPTION, declared anyway and flagged rather than
   * slipped in. TASK-123's guard has to redirect somewhere, and the dashboard
   * set the precedent: TASK-137 declared /login and TASK-138 built it.
   */
  {
    path: 'login',
    loadComponent: placeholder,
    title: 'Sign in — Vegefoods',
    data: { title: 'Sign in', plannedIn: 'TASK-123' },
  },
  {
    path: 'register',
    loadComponent: placeholder,
    title: 'Create an account — Vegefoods',
    data: { title: 'Create an account', plannedIn: 'TASK-123' },
  },

  {
    path: 'about',
    loadComponent: placeholder,
    title: 'About — Vegefoods',
    data: { title: 'About us', plannedIn: 'No Phase 12 task — a recorded gap' },
  },
  {
    path: 'contact',
    loadComponent: placeholder,
    title: 'Contact — Vegefoods',
    data: { title: 'Contact us', plannedIn: 'No Phase 12 task — a recorded gap' },
  },

  /* MUST BE LAST. Angular matches in declaration order. */
  {
    path: '**',
    loadComponent: placeholder,
    title: 'Page not found — Vegefoods',
    data: { title: 'Page not found', plannedIn: 'Nothing — this is the 404' },
  },
];
