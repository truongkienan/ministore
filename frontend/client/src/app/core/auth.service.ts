import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, finalize, map, of, shareReplay, tap } from 'rxjs';
import { CUSTOMER_AUTH } from './api.config';
import { SessionStore } from './session.store';

/** customer-auth-service's LoginResponse, returned by login AND refresh. */
export interface CustomerTokenResponse {
  readonly accessToken: string;
  readonly refreshToken: string;
  readonly tokenType: string;
  readonly expiresIn: number;
}

/**
 * customer-auth-service's RegisterCustomerResponse — AND NOTE WHAT IS NOT IN
 * IT. No access token, no refresh token: registering does not sign anyone in.
 * Probed live, which returns 201 with exactly these two fields. The register
 * page therefore calls login() afterwards, and handles the two failures
 * separately because they mean different things.
 */
export interface CustomerRegistrationResponse {
  readonly customerId: string;
  readonly email: string;
}

/**
 * The storefront's session — TASK-122.
 *
 * TASK-123 builds the register and login PAGES; this is the service they call,
 * built here because the interceptors need `refresh()` and cannot wait for the
 * forms that will eventually drive `login()`.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly session = inject(SessionStore);

  /**
   * The refresh in progress, if any.
   *
   * Not a signal: nothing renders from it, and every reader is an interceptor
   * deciding whether to join one or start one.
   */
  private refreshInFlight: Observable<boolean> | null = null;

  readonly isSignedIn = this.session.isSignedIn;

  /**
   * Creates an account — TASK-123. It does NOT sign the new customer in.
   *
   * THE POST ONLY, deliberately, rather than a register-then-login helper.
   * Whether a successful registration should immediately sign someone in is a
   * product decision belonging to the page, and conflating the two here would
   * hide the fact that the second call can fail on its own — leaving an
   * account that exists while the page reports "registration failed".
   *
   * `fullName` IS REQUIRED BY THE SERVER: RegisterCustomerRequest declares it
   * @NotBlank with @Size(max = 150), and a blank one comes back as a
   * VALIDATION_FAILED fieldError keyed `fullName` (probed).
   */
  register(
    email: string,
    password: string,
    fullName: string,
  ): Observable<CustomerRegistrationResponse> {
    return this.http.post<CustomerRegistrationResponse>(CUSTOMER_AUTH.register, {
      email,
      password,
      fullName,
    });
  }

  login(email: string, password: string): Observable<boolean> {
    /*
     * withCredentials IS REQUIRED ON LOGIN, NOT JUST ON REFRESH — TASK-209, and
     * this is the one that is easy to miss.
     *
     * A cross-origin response's `Set-Cookie` is DISCARDED by the browser unless
     * the request that produced it was made with credentials. Without this the
     * server sets the cookie, the browser throws it away, login appears to
     * succeed — the access token arrives and the shopper sees their account —
     * and then the first refresh fifteen minutes later finds no cookie and signs
     * them out. Nothing errors at the point of the mistake.
     *
     * It matters in development, where the client is on 4200 and the gateway on
     * 8090. In production TASK-179 proxies the API paths same-origin, where it
     * is harmless but still correct.
     */
    return this.http
      .post<CustomerTokenResponse>(
        CUSTOMER_AUTH.login,
        { email, password },
        { withCredentials: true },
      )
      .pipe(
      tap((response) => this.accept(response)),
      map(() => true),
    );
  }

  /**
   * Exchanges the stored refresh token for a new pair.
   *
   * ONE SHARED IN-FLIGHT REQUEST, AND THAT IS NOT AN OPTIMISATION. The server
   * ROTATES the refresh token on every use and revokes the old one (TASK-040:
   * "refresh returns a new token pair and invalidates the old one"). So if a
   * page with four panels 401s on all four at once, four independent refreshes
   * would send the same token four times — the first wins and the other three
   * present a token the server has just revoked, signing the shopper out in
   * the middle of a working session. Sharing makes four 401s produce one
   * refresh.
   *
   * refCount: false KEEPS THE RESULT FOR LATE SUBSCRIBERS. With refCount true
   * the shared observable resets once every subscriber has detached, so a
   * fifth panel arriving a tick later would start a second refresh with the
   * token the first one just rotated away.
   *
   * RETURNS false RATHER THAN THROWING. Every caller is deciding what to do
   * next, and a boolean is easier to branch on than a caught error — the
   * interceptor navigates, the startup restore stays anonymous.
   */
  refresh(): Observable<boolean> {
    const inFlight = this.refreshInFlight;
    if (inFlight !== null) {
      return inFlight;
    }

    /*
     * NO TOKEN IS READ AND NONE IS SENT — TASK-209. The refresh token is an
     * HttpOnly cookie this code cannot see; `withCredentials` is what attaches
     * it, and an empty body is what the endpoint now expects.
     *
     * The old `if (refreshToken === null) return of(false)` guard is gone
     * because there is nothing local left to inspect. `restore()` keeps the
     * equivalent shortcut using the session hint, so an anonymous visitor
     * still makes no refresh call at startup.
     */
    const request = this.http
      .post<CustomerTokenResponse>(CUSTOMER_AUTH.refresh, {}, { withCredentials: true })
      .pipe(
        map((response) => {
          this.accept(response);
          return true;
        }),
        catchError(() => {
          /*
           * The stored token was expired, revoked, or never valid. Clearing it
           * is the point: leaving it in place means every subsequent request
           * attempts the same doomed refresh, and after thirty days of
           * inactivity that is every request the shopper makes.
           */
          this.session.clear();
          return of(false);
        }),
        finalize(() => {
          this.refreshInFlight = null;
        }),
        shareReplay({ bufferSize: 1, refCount: false }),
      );

    this.refreshInFlight = request;
    return request;
  }

  /**
   * Re-establishes a session on startup — the counterpart of holding the
   * access token in memory.
   *
   * A RELOAD DROPS THE ACCESS TOKEN BY DESIGN, so something has to exchange
   * the surviving refresh token for a new one before the first request goes
   * out. app.config.ts runs this in an app initializer and AWAITS it.
   *
   * THE LAZY ALTERNATIVE IS WRONG ON A STOREFRONT, which is worth recording
   * because it is the obvious design. Letting the first 401 trigger the
   * refresh works on the dashboard, where every endpoint requires a token. On
   * the storefront most catalog endpoints are PUBLIC: an unauthenticated
   * request returns 200 with anonymous content, not 401, so a signed-in
   * shopper would see an empty cart and no error anywhere — nothing throws,
   * nothing logs, nothing is obviously broken.
   *
   * IT NEVER REDIRECTS, AND THAT IS WHERE THE DASHBOARD'S PATTERN IS ACTIVELY
   * WRONG HERE. The dashboard treats "no session" as "go and sign in"; on a
   * storefront, no session is the normal state and anonymous browsing is the
   * product. A failed restore means "carry on as a visitor", not "you are
   * locked out".
   */
  restore(): Observable<boolean> {
    /*
     * THE HINT, NOT A TOKEN — TASK-209. There is no longer anything readable to
     * check, so this asks "did a session ever exist in this browser" rather
     * than "is there a token". It is a shortcut and not a decision: a true
     * hint still has to be confirmed by the server, and a false one costs the
     * shopper nothing but a sign-in they were going to do anyway.
     *
     * Without it every anonymous visitor would post /refresh and collect a 401
     * before the first paint, which on a storefront is the common path.
     */
    if (!this.session.hasSession()) {
      return of(false);
    }

    return this.refresh();
  }

  /**
   * Signs out: revokes the refresh token server-side, then clears locally.
   *
   * THE LOCAL CLEAR HAPPENS WHETHER OR NOT THE CALL SUCCEEDS. If the network
   * is down, the shopper pressed "sign out" and must end up signed out —
   * leaving them signed in because a revocation failed is the wrong failure
   * direction. The server-side token then expires on its own schedule.
   */
  logout(): Observable<void> {
    const hadSession = this.session.hasSession();
    this.session.clear();

    /*
     * THE CALL IS STILL MADE WHEN A SESSION EXISTED, because only the server
     * can do the two things that matter: revoke the token, and clear the
     * HttpOnly cookie. Skipping it would leave a valid thirty-day credential
     * in the database and in the browser, with the shopper believing they had
     * signed out.
     *
     * No body and no token — `withCredentials` sends the cookie.
     */
    if (!hadSession) {
      return of(undefined);
    }

    return this.http
      .post<void>(CUSTOMER_AUTH.logout, {}, { withCredentials: true })
      .pipe(catchError(() => of(undefined)));
  }

  private accept(response: CustomerTokenResponse): void {
    this.session.setAccessToken(response.accessToken, response.expiresIn);

    /*
     * The refresh token is not in `response` any more — the server sets it as a
     * cookie and `AuthenticatedResponse` deliberately omits the field, so that
     * an injected script cannot read it out of a response body either. All that
     * is recorded here is that a session exists.
     */
    this.session.rememberSession();
  }
}
