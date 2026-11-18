import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { API_BASE_URL, INTERNAL_AUTH } from './api.config';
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

  const isOurApi = request.url.startsWith(API_BASE_URL);
  const isLogin = request.url === INTERNAL_AUTH.login;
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
      if (error instanceof HttpErrorResponse && error.status === 401 && isOurApi && !isLogin) {
        session.clear();
        permissions.revoke();
        void router.navigate(['/login'], { queryParams: { expired: 'true' } });
      }

      return throwError(() => error);
    }),
  );
};
