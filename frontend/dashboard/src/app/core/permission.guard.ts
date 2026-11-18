import { inject } from '@angular/core';
import { ActivatedRouteSnapshot, CanActivateFn, Router, RouterStateSnapshot } from '@angular/router';
import { PermissionService } from './permission.service';

/**
 * The route-data key a guarded route declares its permission in.
 *
 * Exported so the consistency test can read it rather than repeat the string —
 * a test that hard-codes 'requiredPermission' passes happily after this is
 * renamed, while every guard silently stops finding a permission.
 */
export const REQUIRED_PERMISSION = 'requiredPermission';

/**
 * Refuses a route the signed-in user may not open — TASK-139.
 *
 * THIS IS NOT A SECURITY BOUNDARY, and that sentence is in the task's own
 * description: "restating that the UI check is convenience only and the server
 * remains the real authority." It is restated here because this file is where
 * someone will most want to believe otherwise — a guard reads like a lock.
 *
 * IT IS NOT A LOCK, AND THAT WAS MEASURED RATHER THAN ASSUMED. During TASK-138
 * the real internal token was edited by hand: `perms` gained
 * `superuser:everything`, `roles` was forged to `SUPER_ADMIN`, the signature
 * copied unchanged. This guard would wave that token straight through — it
 * reads the claim and believes it. `GET /api/v1/internal/users` answered 401
 * for it, where the untouched token answered 200. The server verified the
 * signature; this code cannot. TASK-046's `@PreAuthorize` is the boundary.
 *
 * So what this guard is FOR: not showing a user a page that will only 403 at
 * them. That is a courtesy, and courtesies are allowed to be bypassable.
 *
 * THREE OUTCOMES, and the first two are different conditions that are easy to
 * collapse into one by accident:
 *
 *   no session at all        → /login, remembering where they were going
 *   session, lacks the perm  → /unauthorised
 *   session, holds the perm  → through
 *
 * A ROUTE THAT DECLARES NO PERMISSION STILL NEEDS A SESSION. That is what
 * keeps /unauthorised and the wildcard reachable — a signed-in user with no
 * permissions must be able to see the page explaining why, or the 403 page
 * redirects to itself — while still refusing a signed-out visitor, who gets
 * the login page rather than the dashboard's 404.
 */
export const permissionGuard: CanActivateFn = (
  route: ActivatedRouteSnapshot,
  state: RouterStateSnapshot,
) => {
  const permissions = inject(PermissionService);
  const router = inject(Router);

  /*
   * isLoaded, not has(): "signed out" and "signed in holding nothing" are
   * different answers to different questions, and PermissionService draws that
   * distinction for exactly this caller. Sending a signed-in user with no
   * permissions to /login would ask them to do the one thing they have already
   * done.
   */
  if (!permissions.isLoaded()) {
    return router.createUrlTree(['/login'], {
      // Where they were heading, so TASK-138's login can return them to it.
      // Carried as a query parameter rather than router state because it has
      // to survive the full page reload a bookmarked deep link begins with.
      queryParams: { returnUrl: state.url },
    });
  }

  const required = route.data[REQUIRED_PERMISSION];

  // No declared permission: a session was enough. Checked as a string rather
  // than for truthiness so an empty string is treated as a misconfiguration
  // that fails closed, not as "no permission needed".
  if (typeof required !== 'string') {
    return true;
  }

  if (required.length === 0 || !permissions.has(required)) {
    return router.createUrlTree(['/unauthorised']);
  }

  return true;
};
