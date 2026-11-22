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
    it('stores the access token in memory and the refresh token on disk', () => {
      let ok: boolean | undefined;
      auth.login('shopper@example.com', 'password').subscribe((value) => (ok = value));

      const request = http.expectOne(CUSTOMER_AUTH.login);
      expect(request.request.method).toBe('POST');
      expect(request.request.body).toEqual({
        email: 'shopper@example.com',
        password: 'password',
      });
      request.flush(TOKENS);

      expect(ok).toBe(true);
      expect(session.accessToken()).toBe('access-1');
      expect(session.readRefreshToken()).toBe('refresh-1');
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
      session.writeRefreshToken('refresh-0');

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
      session.writeRefreshToken('refresh-0');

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
      session.writeRefreshToken('refresh-0');

      auth.refresh().subscribe();
      http.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);

      auth.refresh().subscribe();
      http.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);
    });

    it('reports false and makes no call with nothing stored', () => {
      let result: boolean | undefined;
      auth.refresh().subscribe((v) => (result = v));

      expect(result).toBe(false);
      http.expectNone(CUSTOMER_AUTH.refresh);
    });

    /**
     * CLEARING ON FAILURE IS THE POINT. Leaving a dead token in place means
     * every later request attempts the same doomed refresh — and after thirty
     * days of inactivity, that is every request the shopper makes.
     */
    it('clears the stored token when the refresh is refused', () => {
      session.writeRefreshToken('refresh-0');

      let result: boolean | undefined;
      auth.refresh().subscribe((v) => (result = v));

      http.expectOne(CUSTOMER_AUTH.refresh).flush(
        { status: 401, code: 'INVALID_REFRESH_TOKEN', message: 'The refresh token is invalid or has expired. Please sign in again.' },
        { status: 401, statusText: 'Unauthorized' },
      );

      expect(result).toBe(false);
      expect(session.readRefreshToken()).toBeNull();
      expect(session.accessToken()).toBeNull();
    });
  });

  describe('restore', () => {
    it('does nothing at all when no refresh token is stored', () => {
      let result: boolean | undefined;
      auth.restore().subscribe((v) => (result = v));

      expect(result).toBe(false);
      http.expectNone(CUSTOMER_AUTH.refresh);
    });

    it('re-establishes the session from the stored token', () => {
      session.writeRefreshToken('refresh-0');

      let result: boolean | undefined;
      auth.restore().subscribe((v) => (result = v));
      http.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);

      expect(result).toBe(true);
      expect(session.isSignedIn()).toBe(true);
    });
  });

  describe('logout', () => {
    it('revokes the refresh token server-side', () => {
      session.writeRefreshToken('refresh-0');
      session.setAccessToken('access-0', 900);

      auth.logout().subscribe();

      const request = http.expectOne(CUSTOMER_AUTH.logout);
      expect(request.request.body).toEqual({ refreshToken: 'refresh-0' });
      request.flush(null);

      expect(session.accessToken()).toBeNull();
      expect(session.readRefreshToken()).toBeNull();
    });

    /**
     * THE LOCAL CLEAR HAPPENS WHETHER OR NOT THE CALL SUCCEEDS. The shopper
     * pressed "sign out"; leaving them signed in because a revocation failed
     * is the wrong failure direction.
     */
    it('signs out locally even when the revocation fails', () => {
      session.writeRefreshToken('refresh-0');
      session.setAccessToken('access-0', 900);

      let completed = false;
      auth.logout().subscribe({ complete: () => (completed = true) });

      http.expectOne(CUSTOMER_AUTH.logout).error(new ProgressEvent('network error'));

      expect(completed).toBe(true);
      expect(session.accessToken()).toBeNull();
      expect(session.readRefreshToken()).toBeNull();
    });

    it('makes no call when there is nothing to revoke', () => {
      auth.logout().subscribe();

      http.expectNone(CUSTOMER_AUTH.logout);
    });
  });
});
