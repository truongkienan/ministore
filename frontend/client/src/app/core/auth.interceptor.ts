import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { API_BASE_URL, CUSTOMER_AUTH } from './api.config';
import { SessionStore } from './session.store';

/**
 * Attaches the customer access token to storefront API calls — TASK-122.
 *
 * ONLY REQUESTS TO OUR OWN GATEWAY GET THE TOKEN, and the origin check is
 * first because it is the whole safeguard. An interceptor that attaches
 * credentials to every outgoing request eventually attaches them to a
 * third-party URL — a payment provider's script, an image CDN — and hands a
 * customer bearer token to someone else's server.
 *
 * IN PRODUCTION API_BASE_URL IS THE EMPTY STRING, and `startsWith('')` is true
 * for every URL, so the check appears to pass for everything. It does not
 * matter there and it is worth knowing why rather than discovering it: with an
 * empty base, every API call is a RELATIVE path, and a relative path cannot
 * reach another origin at all. An absolute third-party URL still fails the
 * `/api/` test below, which is why that test exists as well.
 *
 * THE AUTH ENDPOINTS ARE SKIPPED. Login and register have no token yet;
 * refresh and logout carry the refresh token in their own body and are
 * authenticated by it, not by a bearer header. Sending a stale access token
 * with a sign-in attempt is at best noise and at worst confusing to debug.
 *
 * AN EXISTING Authorization HEADER IS NEVER OVERWRITTEN, so a caller that sets
 * one deliberately keeps it. The dashboard needed this for its scoped
 * password-change token; nothing here does yet, and leaving the guard in place
 * costs nothing and prevents a surprise later.
 */
export const authInterceptor: HttpInterceptorFn = (request, next) => {
  const session = inject(SessionStore);

  const ours =
    request.url.startsWith(API_BASE_URL) &&
    (request.url.startsWith('/api/') || request.url.includes('/api/'));
  const isAuthEndpoint = (Object.values(CUSTOMER_AUTH) as string[]).includes(request.url);
  const alreadyAuthorised = request.headers.has('Authorization');

  const token = session.accessToken();

  if (!ours || isAuthEndpoint || alreadyAuthorised || token === null) {
    return next(request);
  }

  return next(request.clone({ setHeaders: { Authorization: `Bearer ${token}` } }));
};
