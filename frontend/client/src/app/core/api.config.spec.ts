import { API_BASE_URL, CUSTOMER_AUTH, SHOP } from './api.config';
import { environment } from '../../environments/environment';

/**
 * That the build configuration reaches the code — TASK-122.
 *
 * WHAT A UNIT TEST CAN AND CANNOT SHOW HERE. The artifact that matters is the
 * production bundle, which no test running inside the bundle can inspect.
 * Vitest runs against the DEVELOPMENT environment, because that is the
 * configuration `ng test` uses, so these assertions prove the WIRING: the URL
 * derives from `environment` rather than from a literal. The other half is
 * verified against the built output — the production bundle must contain no
 * `localhost:8090` — and recorded as a build check, because an inverted
 * `fileReplacements` would leave every test passing while shipping a
 * developer's localhost.
 */
describe('api.config', () => {
  /**
   * THE ASSERTION THAT MATTERS: derived, not literal. A hard-coded host would
   * pass any test comparing it to that same host, so the comparison is against
   * `environment` — the thing the build swaps.
   */
  it('takes the base URL from the environment', () => {
    expect(API_BASE_URL).toBe(environment.apiBaseUrl);
  });

  /** `ng test` uses the development configuration, so this is the dev value. */
  it('resolves to the development gateway under test', () => {
    expect(environment.production).toBe(false);
    expect(API_BASE_URL).toBe('http://localhost:8090');
  });

  it('composes every auth endpoint from that base', () => {
    for (const url of Object.values(CUSTOMER_AUTH)) {
      expect(url.startsWith(API_BASE_URL)).toBe(true);
      expect(url).toContain('/api/v1/auth/customers/');
    }
  });

  /**
   * THE GATEWAY, NEVER A SERVICE PORT. customer-auth-service answers on 8091
   * and would serve a direct call in development with no token validation, no
   * routing and no CORS policy in front of it.
   */
  it('addresses no service port directly', () => {
    for (const url of Object.values(CUSTOMER_AUTH)) {
      for (const port of ['8091', '8092', '8093', '8094', '8095', '8096', '8097', '8098', '8099']) {
        expect(url).not.toContain(port);
      }
    }
  });

  /**
   * TASK-124's shop endpoints, held to the same rules. Moved here rather than
   * living in shop.service.spec.ts, where the category resource's open request
   * made http.verify() fail a test that needs no TestBed at all.
   */
  it('composes the shop endpoints from the same base, never a service port', () => {
    for (const url of [SHOP.products, SHOP.categories, SHOP.product('slug')]) {
      expect(url.startsWith(API_BASE_URL)).toBe(true);
      expect(url).toContain('/api/v1/shop/');
      expect(url).not.toContain('8094');
    }
  });

  /** A slug with a slash or a space must not break the path. */
  it('encodes the product slug', () => {
    expect(SHOP.product('a b/c')).toContain('a%20b%2Fc');
  });

  /** The four paths verified against CustomerAuthController, not guessed. */
  it('names the four endpoints the controller actually exposes', () => {
    expect(CUSTOMER_AUTH.register).toContain('/register');
    expect(CUSTOMER_AUTH.login).toContain('/login');
    expect(CUSTOMER_AUTH.refresh).toContain('/refresh');
    expect(CUSTOMER_AUTH.logout).toContain('/logout');
  });
});
