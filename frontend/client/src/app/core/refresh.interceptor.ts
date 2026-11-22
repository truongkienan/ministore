import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, switchMap, throwError } from 'rxjs';
import { API_BASE_URL, CUSTOMER_AUTH } from './api.config';
import { AuthService } from './auth.service';

/**
 * Refreshes once on a 401 and retries — TASK-122.
 *
 * THIS IS A SEPARATE FILE FROM authInterceptor, AND THAT IS WHAT MAKES IT
 * SIMPLE. app.config.ts registers them as
 * `[errorInterceptor, refreshInterceptor, authInterceptor]`, and Angular runs
 * interceptors left to right on the way out. So when `next(request)` is called
 * below to retry, the request passes back DOWN through authInterceptor, which
 * attaches the token that has just been refreshed.
 *
 * The dashboard combined both jobs into one interceptor and therefore had to
 * re-clone the retried request with the new token by hand, from the ORIGINAL
 * request rather than the outgoing one — because the outgoing one still
 * carried the stale header. Splitting them removes that step entirely: this
 * file never touches a token.
 *
 * WHICH 401s THIS ACTS ON WAS MEASURED, NOT ASSUMED. Probing the running stack
 * showed two different 401s:
 *
 *   - Spring Security's rejection of a missing or expired token, which carries
 *     NO BODY at all (0 bytes, confirmed on /api/v1/customers/me and
 *     /api/v1/orders/me). THIS is the one worth refreshing for.
 *   - An application 401 from the auth endpoints, carrying the standard
 *     envelope: `INVALID_CREDENTIALS` for a wrong password,
 *     `INVALID_REFRESH_TOKEN` for a dead refresh token.
 *
 * Excluding the auth endpoints therefore does real work rather than being
 * tidiness: without it, a shopper mistyping their password would trigger a
 * token refresh in response, and a refused refresh would try to refresh in
 * order to refresh — for ever.
 *
 * 403 IS DELIBERATELY NOT HANDLED. It means the token is valid and this action
 * is not permitted, which is a page-level problem rather than a session one.
 * Signing someone out is a strange answer to "you may not do that".
 */
export const refreshInterceptor: HttpInterceptorFn = (request, next) => {
  const auth = inject(AuthService);
  const router = inject(Router);

  const ours = request.url.startsWith(API_BASE_URL) && request.url.includes('/api/');
  const isAuthEndpoint = (Object.values(CUSTOMER_AUTH) as string[]).includes(request.url);

  if (!ours || isAuthEndpoint) {
    return next(request);
  }

  return next(request).pipe(
    catchError((error: unknown) => {
      if (!(error instanceof HttpErrorResponse) || error.status !== 401) {
        return throwError(() => error);
      }

      /*
       * AuthService.refresh() shares ONE in-flight request, so a page whose
       * four panels all 401 together produces one refresh rather than four.
       * That matters because the server ROTATES the refresh token on use
       * (TASK-040) — four parallel refreshes would send the same token four
       * times and three of them would present one the server just revoked,
       * ending a working session.
       */
      return auth.refresh().pipe(
        switchMap((refreshed) => {
          if (!refreshed) {
            /*
             * refresh() has already cleared the session. The redirect belongs
             * HERE and not in AuthService.restore(), and the distinction is
             * the storefront's own: this path means the shopper was making a
             * request that needed authentication, so /login is the right
             * answer. A failed restore on startup means they are simply a
             * visitor, and sending a visitor to /login would be wrong.
             */
            void router.navigate(['/login'], {
              queryParams: { expired: 'true', returnUrl: router.url },
            });
            return throwError(() => error);
          }

          // Straight back down the chain: authInterceptor attaches the fresh
          // token on the way through, so nothing here needs to know about it.
          return next(request);
        }),
      );
    }),
  );
};
