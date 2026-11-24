import { Routes } from '@angular/router';
import { customerGuard } from './core/customer.guard';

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
    /*
     * SEARCH AND EVERY FILTER ARE QUERY PARAMETERS ON THIS ROUTE, not routes
     * of their own — TASK-117's mapping (v11.26), and the API agrees: `q`,
     * `category`, `minPrice`, `maxPrice`, `sort`, `page` and `size` are all
     * parameters on one GET /api/v1/shop/products. So TASK-124 adds no route.
     */
    path: 'shop',
    loadComponent: () => import('./pages/shop-page').then((m) => m.ShopPage),
    title: 'Shop — Vegefoods',
    data: { title: 'Products', plannedIn: 'TASK-124' },
  },
  {
    /*
     * PUBLIC, deliberately. A guest browses and even fills a cart before any
     * account exists — cart-service is permitAll for exactly that reason — so
     * this stays outside the guarded group. Only saving to the wishlist needs
     * a session, and the page handles that itself.
     */
    path: 'product/:slug',
    loadComponent: () => import('./pages/product-page').then((m) => m.ProductPage),
    title: 'Product — Vegefoods',
    data: { title: 'Product', plannedIn: 'TASK-125' },
  },
  {
    path: 'cart',
    loadComponent: () => import('./pages/cart-page').then((m) => m.CartPage),
    title: 'Cart — Vegefoods',
    data: { title: 'My cart', plannedIn: 'TASK-126' },
  },
  /*
   * ===========================================================================
   * THE GUARDED GROUP — TASK-123, and the shape is the point.
   * ===========================================================================
   *
   * ONE canActivate ON ONE PARENT, NOT FIVE ON FIVE CHILDREN. Angular runs a
   * parent's guard before resolving children, so this covers routes added
   * later: TASK-130 adds nothing new here because order detail is already
   * inside, and TASK-131's account sub-pages will inherit it for free.
   * Per-child guards are the version where someone adds a page, forgets the
   * guard, and the page is simply open — which no test fails on, because an
   * unguarded page works perfectly for whoever reaches it. v11.17 records the
   * dashboard reaching the same conclusion.
   *
   * COMPONENTLESS, because this application has no layout route to hang it on:
   * `App` holds the shell directly (TASK-120), so there is nothing to render
   * here. The children render into the same outlet they would have anyway and
   * every URL is unchanged — /checkout is still /checkout.
   *
   * THIS path: '' PREFIX-MATCHES, which is the trap the dashboard's
   * ShellLayout route recorded. It is harmless here only because the home
   * route above keeps pathMatch: 'full' and is declared FIRST. Remove either
   * and '/' starts matching this group, finding no child, and backtracking.
   * app.routes.spec.ts asserts both.
   *
   * THE FOUR ROUTES THE TASK NAMES ARE account, checkout, orders AND wishlist.
   * orders/:id is in as well, because a guard on the list and not the detail
   * would leave a bookmarked order page open to anyone with the id.
   */
  {
    path: '',
    canActivate: [customerGuard],
    children: [
      {
        path: 'wishlist',
        loadComponent: () => import('./pages/wishlist-page').then((m) => m.WishlistPage),
        title: 'Wishlist — Vegefoods',
        data: { title: 'My wishlist', plannedIn: 'TASK-127' },
      },
      {
        path: 'checkout',
        loadComponent: () => import('./pages/checkout-page').then((m) => m.CheckoutPage),
        title: 'Checkout — Vegefoods',
        data: { title: 'Checkout', plannedIn: 'TASK-128' },
      },
      /*
       * 'orders' DOES NOT SWALLOW '/orders/123'. A childless route left with
       * unconsumed segments fails to match and the router backtracks to the
       * next candidate, so declaration order between these two is not
       * load-bearing. The wildcard is the one that must stay last.
       */
      {
        path: 'orders',
        loadComponent: () => import('./pages/orders-page').then((m) => m.OrdersPage),
        title: 'My orders — Vegefoods',
        data: { title: 'My orders', plannedIn: 'TASK-130' },
      },
      {
        path: 'orders/:id',
        loadComponent: () => import('./pages/order-detail-page').then((m) => m.OrderDetailPage),
        title: 'Order — Vegefoods',
        data: { title: 'Order detail', plannedIn: 'TASK-130' },
      },
      {
        path: 'account',
        loadComponent: () => import('./pages/account-page').then((m) => m.AccountPage),
        title: 'My account — Vegefoods',
        data: { title: 'My account', plannedIn: 'TASK-131' },
      },
    ],
  },

  /*
   * UNGUARDED ON PURPOSE, AND THAT IS NOT AN OVERSIGHT. A visitor must be able
   * to reach the sign-in and registration pages without a session — guarding
   * them would make the guard redirect to a page the guard refuses, which is a
   * loop. TASK-121 declared both as placeholders ahead of this task; these are
   * the real pages.
   */
  {
    path: 'login',
    loadComponent: () => import('./pages/login-page').then((m) => m.LoginPage),
    title: 'Sign in — Vegefoods',
    data: { title: 'Sign in', plannedIn: 'TASK-123' },
  },
  {
    path: 'register',
    loadComponent: () => import('./pages/register-page').then((m) => m.RegisterPage),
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
