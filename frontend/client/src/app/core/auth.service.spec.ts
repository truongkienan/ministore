import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { AuthService, CustomerTokenResponse } from './auth.service';
import { SessionStore } from './session.store';
import { CUSTOMER_AUTH } from './api.config';

const TOKENS: CustomerTokenResponse = {
  accessToken: 'access-1',
  refreshToken: 'refresh-1',
  tokenType: 'Bearer',
  expiresIn: 900,
};

/**
 * The session service — TASK-122.
 *
 * provideHttpClientTesting() IS NOT OPTIONAL SCAFFOLDING HERE. Angular 22's
 * TestBed resolves HttpClient against a REAL FetchBackend when nothing
 * provides one, so a spec that forgets it does not fail — it calls
 * localhost:8090 for real, and passes or hangs depending on whether the stack
 * happens to be running. Measured in this project, recorded in v11.15.
 */
describe('AuthService', () => {
  let auth: AuthService;
  let session: SessionStore;
  let http: HttpTestingController;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });

    auth = TestBed.inject(AuthService);
    session = TestBed.inject(SessionStore);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    localStorage.clear();
  });

  describe('login', () => {
    it('stores the access token in memory and records the session', () => {
      let ok: boolean | undefined;
      auth.login('shopper@example.com', 'password').subscribe((value) => (ok = value));

      const request = http.expectOne(CUSTOMER_AUTH.login);
      expect(request.request.method).toBe('POST');

      /*
       * withCredentials ON LOGIN, AND THIS IS THE EASY ONE TO MISS — TASK-209.
       *
       * A cross-origin response's `Set-Cookie` is DISCARDED by the browser
       * unless the request that produced it was made with credentials. Without
       * it the server sets the cookie, the browser throws it away, login
       * appears to succeed — the access token arrives and the shopper sees their
       * account — and the first refresh fifteen minutes later finds no cookie
       * and signs them out. Nothing errors at the point of the mistake, which
       * is why it is asserted here rather than left to a live probe.
       */
      expect(request.request.withCredentials).toBe(true);
      expect(request.request.body).toEqual({
        email: 'shopper@example.com',
        password: 'password',
      });
      request.flush(TOKENS);

      expect(ok).toBe(true);
      expect(session.accessToken()).toBe('access-1');
      expect(session.hasSession()).toBe(true);
      expect(session.isSignedIn()).toBe(true);
    });
  });

  describe('refresh', () => {
    /**
     * ONE SHARED IN-FLIGHT REQUEST, AND THIS IS THE TEST THAT MATTERS.
     *
     * The server ROTATES the refresh token on every use and revokes the old
     * one (TASK-040). So three parallel refreshes would send the same token
     * three times: the first succeeds and the other two present a token the
     * server has just revoked, ending a session that was working. expectOne
     * fails if more than one request was made, which is precisely the defect.
     */
    it('makes one request for three simultaneous callers', () => {
      session.rememberSession();

      const results: boolean[] = [];
      auth.refresh().subscribe((v) => results.push(v));
      auth.refresh().subscribe((v) => results.push(v));
      auth.refresh().subscribe((v) => results.push(v));

      http.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);

      expect(results).toEqual([true, true, true]);
      expect(session.accessToken()).toBe('access-1');
    });

    /**
     * A LATE SUBSCRIBER JOINS THE SAME RESULT rather than starting a second
     * refresh. With refCount: true the shared observable resets once every
     * subscriber has detached, so a request arriving a tick later would send
     * the token the first refresh just rotated away.
     */
    it('replays the result to a caller arriving after it completed', async () => {
      session.rememberSession();

      const first = auth.refresh();
      let firstResult: boolean | undefined;
      first.subscribe((v) => (firstResult = v));
      http.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);
      expect(firstResult).toBe(true);

      let replayed: boolean | undefined;
      first.subscribe((v) => (replayed = v));
      expect(replayed).toBe(true);
    });

    it('starts a fresh request after the previous one finished', () => {
      session.rememberSession();

      auth.refresh().subscribe();
      http.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);

      auth.refresh().subscribe();
      http.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);
    });

    /**
     * THIS TEST'S PREMISE CHANGED WITH TASK-209, so it asserts the opposite and
     * says why.
     *
     * It used to be "reports false and makes no call with nothing stored", and
     * `refresh()` could honour that: it read the token from `localStorage` and
     * returned early when there was none. **There is nothing local left to
     * read.** The token is an HttpOnly cookie, so the only way to find out
     * whether a session exists is to ask the server.
     *
     * The shortcut did not disappear, it MOVED — `restore()` checks the session
     * hint, which is what keeps an anonymous visitor from posting /refresh
     * before the first paint. That is where the "makes no call" guarantee now
     * lives, and it is tested under `restore` below.
     */
    it('always asks the server, because there is nothing local to check', () => {
      let result: boolean | undefined;
      auth.refresh().subscribe((v) => (result = v));

      const request = http.expectOne(CUSTOMER_AUTH.refresh);

      /*
       * AN EMPTY BODY AND withCredentials — the cookie is what carries the
       * token, and without `withCredentials` the browser would not send it.
       * Asserted because a request that omits it still LOOKS correct: it
       * reaches the server, which answers 401, and the shopper is signed out
       * with nothing in the console.
       */
      expect(request.request.body).toEqual({});
      expect(request.request.withCredentials).toBe(true);

      request.flush(
        { status: 401, code: 'INVALID_REFRESH_TOKEN', message: 'No refresh token was presented.' },
        { status: 401, statusText: 'Unauthorized' },
      );

      expect(result).toBe(false);
    });

    /**
     * CLEARING ON FAILURE IS THE POINT. Leaving a dead token in place means
     * every later request attempts the same doomed refresh — and after thirty
     * days of inactivity, that is every request the shopper makes.
     */
    it('clears the session when the refresh is refused', () => {
      session.rememberSession();

      let result: boolean | undefined;
      auth.refresh().subscribe((v) => (result = v));

      http.expectOne(CUSTOMER_AUTH.refresh).flush(
        { status: 401, code: 'INVALID_REFRESH_TOKEN', message: 'The refresh token is invalid or has expired. Please sign in again.' },
        { status: 401, statusText: 'Unauthorized' },
      );

      expect(result).toBe(false);
      expect(session.hasSession()).toBe(false);
      expect(session.accessToken()).toBeNull();
    });
  });

  describe('restore', () => {
    it('does nothing at all when this browser has no session', () => {
      let result: boolean | undefined;
      auth.restore().subscribe((v) => (result = v));

      expect(result).toBe(false);
      http.expectNone(CUSTOMER_AUTH.refresh);
    });

    it('re-establishes the session from the cookie', () => {
      session.rememberSession();

      let result: boolean | undefined;
      auth.restore().subscribe((v) => (result = v));
      http.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);

      expect(result).toBe(true);
      expect(session.isSignedIn()).toBe(true);
    });
  });

  describe('logout', () => {
    it('revokes the token and clears the cookie server-side', () => {
      session.rememberSession();
      session.setAccessToken('access-0', 900);

      auth.logout().subscribe();

      const request = http.expectOne(CUSTOMER_AUTH.logout);

      /*
       * AN EMPTY BODY — TASK-209. The token used to travel here; it is HttpOnly
       * now, so the browser attaches it and `withCredentials` asks it to.
       *
       * The call is still MADE, which is the part worth keeping: only the server
       * can revoke the token and clear the cookie, and skipping it would leave a
       * valid thirty-day credential in both places while the shopper believed
       * they had signed out.
       */
      expect(request.request.body).toEqual({});
      expect(request.request.withCredentials).toBe(true);
      request.flush(null);

      expect(session.accessToken()).toBeNull();
      expect(session.hasSession()).toBe(false);
    });

    /**
     * THE LOCAL CLEAR HAPPENS WHETHER OR NOT THE CALL SUCCEEDS. The shopper
     * pressed "sign out"; leaving them signed in because a revocation failed
     * is the wrong failure direction.
     */
    it('signs out locally even when the revocation fails', () => {
      session.rememberSession();
      session.setAccessToken('access-0', 900);

      let completed = false;
      auth.logout().subscribe({ complete: () => (completed = true) });

      http.expectOne(CUSTOMER_AUTH.logout).error(new ProgressEvent('network error'));

      expect(completed).toBe(true);
      expect(session.accessToken()).toBeNull();
      expect(session.hasSession()).toBe(false);
    });

    it('makes no call when there is nothing to revoke', () => {
      auth.logout().subscribe();

      http.expectNone(CUSTOMER_AUTH.logout);
    });
  });
});
