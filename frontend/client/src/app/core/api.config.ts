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
/**
 * address-service's hierarchy and customer-service's address book — TASK-128.
 *
 * THE HIERARCHY IS PUBLIC and the address book is not. address-service's
 * controller is permitAll because "requiring a token would break the
 * guest-checkout case its SecurityConfig exists to allow" (v7.2), while
 * `/api/v1/customers/me/addresses` authorizes by ownership against the token
 * subject.
 *
 * address-service WAS UNROUTED AT THE GATEWAY until TASK-125 — `ADDRESS_URI`
 * had been configured since TASK-005 with no predicate using it, found by
 * `RouteCoverageTest` on its first run. This task is the first to need it.
 */
export const ADDRESS = {
  countries: `${API_BASE_URL}/api/v1/addresses/countries`,
  provinces: (countryCode: string) =>
    `${API_BASE_URL}/api/v1/addresses/countries/${encodeURIComponent(countryCode)}/provinces`,
  /** THREE TIERS: there is no district level — see address.types.ts. */
  wards: (provinceCode: string) =>
    `${API_BASE_URL}/api/v1/addresses/provinces/${encodeURIComponent(provinceCode)}/wards`,
  myAddresses: `${API_BASE_URL}/api/v1/customers/me/addresses`,
  /** Edit and delete take the id in the path; there is no set-default route. */
  myAddress: (addressId: string) =>
    `${API_BASE_URL}/api/v1/customers/me/addresses/${encodeURIComponent(addressId)}`,
} as const;

/**
 * The customer's own profile — TASK-131.
 *
 * `/me` AND NOTHING ELSE. `CustomerProfileController` also exposes
 * `/api/v1/customers/{customerId}`, which authorizes by OWNERSHIP against the
 * caller's own id and answers **403 `ACCESS_DENIED`** for anyone else's —
 * probed. So the id-bearing form can only ever return what `/me` returns, and
 * offering it here would be a second, forgeable way to say whose profile this
 * is. The client never builds that URL.
 */
export const PROFILE = {
  me: `${API_BASE_URL}/api/v1/customers/me`,
} as const;

/**
 * order-service's checkout and order creation — TASK-128.
 *
 * TWO ENDPOINTS, ONE REQUEST SHAPE. `POST /checkout/preview` prices without
 * persisting; `POST /orders` commits. The server deliberately reuses
 * `CheckoutRequest` for both: "creating an order is the same decision as
 * previewing it, committed; a separate request type would be two names for one
 * shape and an invitation for them to drift."
 *
 * `POST /orders` REQUIRES AN `Idempotency-Key` HEADER the task description
 * never mentions — see checkout.service.ts.
 */
export const CHECKOUT = {
  preview: `${API_BASE_URL}/api/v1/checkout/preview`,
  orders: `${API_BASE_URL}/api/v1/orders`,
} as const;

/**
 * payment-service, through the gateway — TASK-129.
 *
 * `/api/v1/payments/{orderId}/paypal` and its capture. Both are authenticated
 * by the STOREFRONT issuer and authorized by ownership against the payment's
 * customer id, so a shopper can only pay for their own order.
 */
export const PAYMENT = {
  paypal: (orderId: string) =>
    `${API_BASE_URL}/api/v1/payments/${encodeURIComponent(orderId)}/paypal`,
  capture: (orderId: string) =>
    `${API_BASE_URL}/api/v1/payments/${encodeURIComponent(orderId)}/paypal/capture`,
} as const;

/**
 * The shopper's own notifications — TASK-132.
 *
 * `/me/` throughout: the customer comes from the token subject, so there is
 * no id in any of these paths to get wrong.
 */
export const NOTIFICATIONS = {
  list: `${API_BASE_URL}/api/v1/me/notifications`,
  unreadCount: `${API_BASE_URL}/api/v1/me/notifications/unread-count`,
  markRead: (id: string) =>
    `${API_BASE_URL}/api/v1/me/notifications/${encodeURIComponent(id)}/read`,
  markAllRead: `${API_BASE_URL}/api/v1/me/notifications/read`,
} as const;

export const WISHLIST = {
  get: `${API_BASE_URL}/api/v1/wishlist`,
  items: `${API_BASE_URL}/api/v1/wishlist/items`,
  item: (variantId: string) =>
    `${API_BASE_URL}/api/v1/wishlist/items/${encodeURIComponent(variantId)}`,
  moveToCart: (variantId: string) =>
    `${API_BASE_URL}/api/v1/wishlist/items/${encodeURIComponent(variantId)}/move-to-cart`,
} as const;
