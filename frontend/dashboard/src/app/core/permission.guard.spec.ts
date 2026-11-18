import { TestBed } from '@angular/core/testing';
import {
  ActivatedRouteSnapshot,
  Router,
  RouterStateSnapshot,
  UrlTree,
  provideRouter,
} from '@angular/router';
import { PermissionService } from './permission.service';
import { permissionGuard } from './permission.guard';

/**
 * That an unauthorised route redirects to the 403 page — TASK-139's expected
 * result, first half.
 *
 * THE TWO REFUSALS ARE DIFFERENT AND EASY TO COLLAPSE INTO ONE. "Not signed
 * in" and "signed in without this permission" both end in a redirect, so a
 * guard that sent everyone to /unauthorised would pass any test asking only
 * "was it refused?". Every test here asserts WHICH destination, and the pair
 * of tests at the top is the one that would catch the collapse.
 */
describe('permissionGuard', () => {
  let permissions: PermissionService;
  let router: Router;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([])] });

    permissions = TestBed.inject(PermissionService);
    router = TestBed.inject(Router);
  });

  /** Runs the guard in an injection context, as the router would. */
  function runGuard(options: { requiredPermission?: string; url?: string } = {}) {
    const route = {
      data: options.requiredPermission === undefined
        ? {}
        : { requiredPermission: options.requiredPermission },
    } as unknown as ActivatedRouteSnapshot;

    const state = { url: options.url ?? '/orders' } as RouterStateSnapshot;

    return TestBed.runInInjectionContext(() => permissionGuard(route, state));
  }

  /**
   * The path a returned UrlTree points at, ignoring query parameters.
   *
   * Takes the guard's declared return type rather than the narrower one this
   * guard actually produces. CanActivateFn is typed MaybeAsync<GuardResult>,
   * which also admits a Promise, an Observable and a RedirectCommand — so a
   * helper typed `boolean | UrlTree` does not compile against it. Narrowing
   * here, and failing loudly on anything unexpected, beats casting: if the
   * guard is ever made async, these tests must say so rather than silently
   * stringify a Promise.
   */
  function pathOf(result: ReturnType<typeof permissionGuard>): string {
    if (typeof result === 'boolean') {
      return result ? '(allowed)' : '(refused, no redirect)';
    }
    if (result instanceof UrlTree) {
      return router.serializeUrl(result).split('?')[0];
    }
    throw new Error(`the guard returned something these tests do not handle: ${String(result)}`);
  }

  /** The same narrowing, where a test needs the tree itself. */
  function urlTreeOf(result: ReturnType<typeof permissionGuard>): UrlTree {
    if (!(result instanceof UrlTree)) {
      throw new Error('expected a redirect, got ' + String(result));
    }
    return result;
  }

  describe('a signed-out visitor', () => {
    /**
     * /login, NOT /unauthorised. Telling someone who has not signed in that
     * they lack a permission asks them to fix the wrong thing.
     */
    it('is sent to the login page, not the 403 page', () => {
      permissions.revoke();

      const result = runGuard({ requiredPermission: 'order:read' });

      expect(pathOf(result)).toBe('/login');
    });

    it('is sent to the login page even for a route needing no permission', () => {
      permissions.revoke();

      expect(pathOf(runGuard())).toBe('/login');
    });

    /** So TASK-138's login can return them where they were going. */
    it('carries the attempted url as returnUrl', () => {
      permissions.revoke();

      const result = urlTreeOf(runGuard({ requiredPermission: 'order:read', url: '/orders' }));

      expect(result.queryParams['returnUrl']).toBe('/orders');
    });
  });

  describe('a signed-in user lacking the permission', () => {
    /** THE EXPECTED RESULT, stated almost verbatim. */
    it('is redirected to the 403 page', () => {
      permissions.grant(['product:read', 'inventory:read']);

      const result = runGuard({ requiredPermission: 'order:read' });

      expect(pathOf(result)).toBe('/unauthorised');
    });

    /**
     * EXACT MATCH, as PermissionService promises: product:update does not
     * imply product:read. Inventing the implication here would open a page the
     * server then refuses.
     */
    it('is not let through by a write permission on the same resource', () => {
      permissions.grant(['product:update', 'product:create', 'product:delete']);

      expect(pathOf(runGuard({ requiredPermission: 'product:read' }))).toBe('/unauthorised');
    });

    /** An empty declared permission is a misconfiguration; fail closed. */
    it('refuses a route declaring an empty permission string', () => {
      permissions.grant(['order:read']);

      expect(pathOf(runGuard({ requiredPermission: '' }))).toBe('/unauthorised');
    });
  });

  describe('a signed-in user holding the permission', () => {
    it('is allowed through', () => {
      permissions.grant(['order:read']);

      expect(runGuard({ requiredPermission: 'order:read' })).toBe(true);
    });

    /**
     * A ROUTE WITH NO DECLARED PERMISSION NEEDS ONLY A SESSION. This is what
     * keeps the 403 page reachable: a user refused everything must still be
     * able to read the page explaining why, or it redirects to itself.
     */
    it('is allowed onto a route that declares no permission', () => {
      permissions.grant(['order:read']);

      expect(runGuard()).toBe(true);
    });

    /**
     * The case above, at its limit: signed in holding exactly one permission
     * that no route requires. Still gets the 403 page rather than a loop.
     */
    it('reaches the 403 page while holding nothing a route wants', () => {
      permissions.grant(['audit:read']);

      expect(runGuard()).toBe(true);
    });
  });

  /**
   * The guard reads live signal state, so a grant arriving between two
   * navigations changes the answer. That is what sign-in does.
   */
  it('changes its answer when permissions arrive', () => {
    permissions.revoke();
    expect(pathOf(runGuard({ requiredPermission: 'order:read' }))).toBe('/login');

    permissions.grant(['product:read']);
    expect(pathOf(runGuard({ requiredPermission: 'order:read' }))).toBe('/unauthorised');

    permissions.grant(['order:read']);
    expect(runGuard({ requiredPermission: 'order:read' })).toBe(true);
  });
});
