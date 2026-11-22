import { CanActivateFn, RedirectCommand, Router } from '@angular/router';
import { inject } from '@angular/core';
import { SessionStore } from './session.store';

/**
 * Keeps an anonymous visitor out of the signed-in routes — TASK-123.
 *
 * ONE DECLARATION ON ONE PARENT, NOT FIVE ON FIVE CHILDREN. Angular runs a
 * parent's canActivate before resolving its children, so app.routes.ts groups
 * account, orders, orders/:id, checkout and wishlist under a single
 * componentless route and puts this here. Per-child guards are the version
 * where TASK-130 adds order detail, or TASK-131 adds an account sub-page,
 * forgets the guard, and the page is simply open — which nothing fails on,
 * because an unguarded page works perfectly for whoever reaches it. v11.17
 * records the dashboard reaching the same conclusion.
 *
 * state.url, NOT router.url, AND THAT IS THE ONE TRAP HERE. Inside a guard the
 * navigation has not committed, so `router.url` is still the page the shopper
 * is LEAVING. Using it sends them back to where they already were and loses
 * the destination entirely — and it does so silently, because the redirect
 * still works and still lands somewhere plausible.
 *
 * A QUERY PARAMETER rather than router state, because the returnUrl has to
 * survive the full page reload that a bookmarked deep link begins with. Router
 * state lives in memory and is gone before the guard ever runs in that case.
 *
 * RedirectCommand RATHER THAN router.navigate() plus `return false`. The
 * navigate-and-deny pair starts a second navigation while the first is still
 * being cancelled; RedirectCommand is the supported way to say "not this one,
 * that one" and leaves the router with a single navigation to reason about.
 *
 * NO PERMISSIONS, deliberately. The dashboard's equivalent reads a `perms`
 * claim because internal accounts have roles; a customer either has a session
 * or does not. `docs/authentication.md` gives customer tokens no permission
 * claim at all, so there is nothing here to check beyond the session.
 */
export const customerGuard: CanActivateFn = (_route, state) => {
  const session = inject(SessionStore);
  const router = inject(Router);

  if (session.isSignedIn()) {
    return true;
  }

  return new RedirectCommand(
    router.parseUrl(`/login?returnUrl=${encodeURIComponent(state.url)}`),
  );
};
