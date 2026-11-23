import { environment } from '../../environments/environment';

/**
 * Where the storefront sends its requests — TASK-122.
 *
 * TASK-118 deliberately left this absent, naming this task: "`API_BASE_URL` IS
 * DELIBERATELY ABSENT: TASK-122 owns the HTTP layer and TASK-133 the build
 * configuration" (v11.27).
 *
 * THE ENVIRONMENT STRUCTURE LANDS HERE, WHICH IS THE REVERSE OF THE DASHBOARD.
 * There, TASK-138 used a plain constant on the grounds that TASK-146 should
 * choose the development/production split rather than inherit it. This task's
 * description says "the environment-based API base URL" outright, so the split
 * is chosen now and TASK-133 inherits it.
 *
 * EVERYTHING GOES THROUGH THE GATEWAY, NEVER A SERVICE PORT. The gateway
 * verifies the token, applies CORS, and routes each path to its service;
 * customer-auth-service on 8091 would answer a direct call in development with
 * none of that in front of it. api.config.spec.ts asserts no service port
 * appears in any endpoint here.
 *
 * SO A HARD-CODED HOST IN THIS FILE IS A BUG, NOT A SHORTCUT: it survives the
 * build untouched and ships a developer's localhost to production. The spec
 * compares against `environment`, which is the thing the build swaps.
 */
export const API_BASE_URL = environment.apiBaseUrl;

/**
 * customer-auth-service's endpoints, as the gateway exposes them.
 *
 * All four are real and verified against CustomerAuthController: register,
 * login, refresh and logout under /api/v1/auth/customers. The gateway routes
 * the whole prefix through its `customer-auth` predicate.
 */
export const CUSTOMER_AUTH = {
  register: `${API_BASE_URL}/api/v1/auth/customers/register`,
  login: `${API_BASE_URL}/api/v1/auth/customers/login`,
  refresh: `${API_BASE_URL}/api/v1/auth/customers/refresh`,
  logout: `${API_BASE_URL}/api/v1/auth/customers/logout`,
} as const;

/**
 * catalog-service's public browsing endpoints — TASK-124.
 *
 * PUBLIC, AND DELIBERATELY SO. ShopController carries no @PreAuthorize
 * anywhere and its own comment says why: "a guest shopper browses before any
 * account exists, which cart-service depends on." So authInterceptor attaches
 * a token when there is one and these work perfectly without.
 *
 * THERE IS NO SEPARATE SEARCH ENDPOINT. TASK-124's description asks for "the
 * search box against the search endpoint", but search is the `q` parameter on
 * `products` alongside category, price, currency and sort — which is what
 * TASK-117's mapping recorded (v11.26) and what the controller confirms. One
 * call serves browsing, filtering, sorting and searching.
 */
export const SHOP = {
  products: `${API_BASE_URL}/api/v1/shop/products`,
  categories: `${API_BASE_URL}/api/v1/shop/categories`,
  /** Detail is TASK-125's; the path is here so both read one definition. */
  product: (slug: string) => `${API_BASE_URL}/api/v1/shop/products/${encodeURIComponent(slug)}`,
} as const;

/**
 * cart-service — TASK-125, AND THESE WERE UNREACHABLE UNTIL THIS TASK.
 *
 * `CART_URI` had been in `infra/.env` since Phase 9 with no gateway route
 * using it, so every one of these answered 404 at the gateway while the
 * service served them perfectly on 8097. The third instance of that defect
 * (v11.23 records order-service), and found the same way: every cart test is
 * a MockMvc test inside the service, so none could exercise the front door.
 *
 * ONE SERVICE, TWO PREFIXES. cart-service owns the wishlist controller too.
 *
 * `cart` IS SINGULAR. `/api/v1/carts` 404s — a shopper has one cart and the
 * path says so, with no id in it at all: ownership comes from the token, so
 * there is nothing to tamper with.
 */
export const CART = {
  get: `${API_BASE_URL}/api/v1/cart`,
  items: `${API_BASE_URL}/api/v1/cart/items`,
  item: (variantId: string) => `${API_BASE_URL}/api/v1/cart/items/${encodeURIComponent(variantId)}`,
  /** TASK-086's merge, called once after login by the only holder of both tokens. */
  merge: `${API_BASE_URL}/api/v1/cart/merge`,
} as const;

/**
 * The wishlist — and UNLIKE THE CART IT REQUIRES AUTHENTICATION. Probed: a
 * POST with no token is 401, where the same call to the cart succeeds as a
 * guest. So the two actions on one product page have different preconditions.
 */
export const WISHLIST = {
  get: `${API_BASE_URL}/api/v1/wishlist`,
  items: `${API_BASE_URL}/api/v1/wishlist/items`,
  item: (variantId: string) =>
    `${API_BASE_URL}/api/v1/wishlist/items/${encodeURIComponent(variantId)}`,
  moveToCart: (variantId: string) =>
    `${API_BASE_URL}/api/v1/wishlist/items/${encodeURIComponent(variantId)}/move-to-cart`,
} as const;
