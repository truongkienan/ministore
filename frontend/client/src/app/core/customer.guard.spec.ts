import { TestBed } from '@angular/core/testing';
import { ActivatedRouteSnapshot, RedirectCommand, Router, RouterStateSnapshot, provideRouter } from '@angular/router';
import { customerGuard } from './customer.guard';
import { SessionStore } from './session.store';
import { routes } from '../app.routes';

/**
 * The guard in isolation — TASK-123.
 *
 * app.routes.spec.ts exercises it end to end through the router, which is
 * where the expected result lives. This file holds the two things that are
 * hard to see from there: that the redirect is built from `state.url` rather
 * than the router's current URL, and that it is a RedirectCommand rather than
 * a navigate-and-deny pair.
 */
describe('customerGuard', () => {
  let session: SessionStore;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({ providers: [provideRouter(routes)] });
    session = TestBed.inject(SessionStore);
  });

  afterEach(() => localStorage.clear());

  /** A snapshot carrying only what the guard reads. */
  function stateFor(url: string): RouterStateSnapshot {
    return { url } as RouterStateSnapshot;
  }

  function run(url: string) {
    return TestBed.runInInjectionContext(() =>
      customerGuard({} as ActivatedRouteSnapshot, stateFor(url)),
    );
  }

  it('admits a shopper with a live session', () => {
    session.setAccessToken('a-live-token', 900);

    expect(run('/checkout')).toBe(true);
  });

  /**
   * EXPIRY, NOT PRESENCE. A token held past its fifteen minutes is not a
   * session — admitting it means the page loads and then every request on it
   * 401s, which reads as a broken page rather than a finished session.
   */
  it('refuses an expired token', () => {
    session.setAccessToken('a-stale-token', -1);

    expect(run('/checkout')).toBeInstanceOf(RedirectCommand);
  });

  /**
   * THE ONE TRAP WORTH A TEST OF ITS OWN. Inside a guard the navigation has
   * not committed, so `router.url` is still the page being LEFT. Building the
   * returnUrl from it sends the shopper back where they already were and
   * loses the destination — silently, because the redirect still works and
   * still lands somewhere plausible.
   *
   * The router sits at '/' here while the guard is asked about '/checkout', so
   * a version reading router.url would produce returnUrl=%2F and pass any
   * assertion that only checked a returnUrl was present.
   */
  it('builds the returnUrl from the target, not the current URL', () => {
    const router = TestBed.inject(Router);
    expect(router.url).toBe('/');

    const result = run('/orders/abc-123');

    expect(result).toBeInstanceOf(RedirectCommand);
    const redirect = (result as RedirectCommand).redirectTo.toString();
    expect(redirect).toContain('/login');
    expect(redirect).toContain(`returnUrl=${encodeURIComponent('/orders/abc-123')}`);
    expect(redirect).not.toContain('returnUrl=%2F&');
  });

  /** A URL with query parameters of its own must survive the round trip. */
  it('encodes a destination that already carries query parameters', () => {
    const result = run('/checkout?step=address&from=cart');

    const redirect = (result as RedirectCommand).redirectTo.toString();
    expect(redirect).toContain(encodeURIComponent('/checkout?step=address&from=cart'));
  });

  /**
   * RedirectCommand RATHER THAN router.navigate() plus `return false`. The
   * navigate-and-deny pair starts a second navigation while the first is
   * still being cancelled; this is the supported way to say "not this one,
   * that one" and leaves the router one navigation to reason about.
   */
  it('redirects rather than navigating and denying', () => {
    const router = TestBed.inject(Router);
    const navigate = vi.spyOn(router, 'navigate');

    const result = run('/account');

    expect(result).toBeInstanceOf(RedirectCommand);
    expect(navigate).not.toHaveBeenCalled();
  });
});
