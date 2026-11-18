import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, switchMap, throwError } from 'rxjs';
import { API_BASE_URL, INTERNAL_AUTH } from './api.config';
import { AuthService } from './auth.service';
import { PermissionService } from './permission.service';
import { SessionStore } from './session.store';

/**
 * Attaches the internal token to dashboard API calls — TASK-140.
 *
 * TASK-138 set the Authorization header by hand in the one place that needed
 * it. TASK-140 is the first task calling six endpoints, and TASK-141 onwards
 * add dozens, so the hand-written header becomes the thing someone forgets on
 * the seventh call — which fails as a 401 that looks like an expired session
 * rather than a missing line.
 *
 * ONLY REQUESTS TO OUR OWN GATEWAY GET THE TOKEN. An interceptor that attaches
 * credentials to every outgoing request will eventually attach them to a
 * third-party URL — an avatar host, an analytics beacon — and hand an internal
 * bearer token to someone else's server. The origin check is the whole
 * safeguard, so it is first.
 *
 * THE LOGIN ENDPOINT IS SKIPPED. There is no token yet, and sending a stale
 * one with a sign-in attempt is at best noise.
 *
 * AN EXISTING HEADER IS NEVER OVERWRITTEN, which is what keeps
 * AuthService.changePassword working: it sets the scoped password-change token
 * explicitly, and that is deliberately NOT the session token this would
 * otherwise attach.
 */
export const authInterceptor: HttpInterceptorFn = (request, next) => {
  const session = inject(SessionStore);
  const permissions = inject(PermissionService);
  const router = inject(Router);
  const auth = inject(AuthService);

  const isOurApi = request.url.startsWith(API_BASE_URL);
  const isLogin = request.url === INTERNAL_AUTH.login;
  const isRefresh = request.url === INTERNAL_AUTH.refresh;
  const alreadyAuthorised = request.headers.has('Authorization');

  const token = session.read()?.accessToken;

  const outgoing =
    isOurApi && !isLogin && !alreadyAuthorised && token !== undefined
      ? request.clone({ setHeaders: { Authorization: `Bearer ${token}` } })
      : request;

  return next(outgoing).pipe(
    catchError((error: unknown) => {
      /*
       * A 401 on a dashboard call means the token expired or was revoked —
       * the session is over whether or not the user has noticed.
       *
       * WITHOUT THIS the page simply stops working: requests fail, the sidenav
       * still shows every item the stale permission set allows, and nothing
       * navigates anywhere, because the route guard only runs on navigation
       * and the user is not navigating. Signed in, nothing works, nothing
       * explained.
       *
       * 403 IS DELIBERATELY NOT HANDLED HERE. It means the token is valid and
       * the user lacks this permission, which is a page-level problem, not a
       * session one — signing them out would be a strange answer to "you may
       * not do that".
       */
      const shouldTryRefresh =
        error instanceof HttpErrorResponse &&
        error.status === 401 &&
        isOurApi &&
        !isLogin &&
        !isRefresh;

      if (shouldTryRefresh) {
        /*
         * REFRESH ONCE, THEN RETRY — TASK-141.
         *
         * Before this, a 401 signed the user out, which meant every dashboard
         * session ended after the access token's 15 minutes while a 12-hour
         * refresh token sat unused in sessionStorage.
         *
         * isRefresh IS WHAT STOPS THIS RECURSING. The retry goes back through
         * this same interceptor, so a refresh call that itself 401s would try
         * to refresh in order to refresh, for ever. Excluding the refresh
         * endpoint turns that into one clean sign-out.
         *
         * AuthService.refresh() shares one in-flight request, so four panels
         * failing together produce ONE refresh rather than four — which
         * matters because the server rotates the token and the losers would
         * present a revoked one.
         */
        return auth.refresh().pipe(
          switchMap((refreshed) => {
            if (!refreshed) {
              // refresh() has already cleared the session.
              void router.navigate(['/login'], { queryParams: { expired: 'true' } });
              return throwError(() => error);
            }

            // Rebuilt from the ORIGINAL request, not the outgoing one: that
            // still carries the stale bearer token, and reusing it would 401
            // again and look like the refresh had failed.
            const token = session.read()?.accessToken;
            const retried =
              token === undefined
                ? request
                : request.clone({ setHeaders: { Authorization: `Bearer ${token}` } });

            return next(retried);
          }),
        );
      }

      if (error instanceof HttpErrorResponse && error.status === 401 && isOurApi && isRefresh) {
        // The refresh itself was refused: the session is over.
        session.clear();
        permissions.revoke();
        void router.navigate(['/login'], { queryParams: { expired: 'true' } });
      }

      return throwError(() => error);
    }),
  );
};
