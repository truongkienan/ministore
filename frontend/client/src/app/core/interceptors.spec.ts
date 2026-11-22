import { TestBed } from '@angular/core/testing';
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router, provideRouter } from '@angular/router';
import { API_BASE_URL, CUSTOMER_AUTH } from './api.config';
import { ErrorNotifier, errorInterceptor } from './error.interceptor';
import { SESSION_OVER } from './api-error';
import { SessionStore } from './session.store';
import { authInterceptor } from './auth.interceptor';
import { refreshInterceptor } from './refresh.interceptor';
import { routes } from '../app.routes';
import { appConfig } from '../app.config';

const PROTECTED = `${API_BASE_URL}/api/v1/customers/me`;

const TOKENS = {
  accessToken: 'fresh-access',
  refreshToken: 'fresh-refresh',
  tokenType: 'Bearer',
  expiresIn: 900,
};

/**
 * The interceptor chain — TASK-122.
 *
 * THE ORDER UNDER TEST IS THE APPLICATION'S OWN, and registering it in the
 * same order as app.config.ts is what makes these tests mean anything: the
 * whole design rests on authInterceptor being INNERMOST, so the retry passes
 * back through it and picks up the refreshed token without the refresh
 * interceptor touching a token at all.
 */
describe('the interceptor chain', () => {
  let http: HttpClient;
  let backend: HttpTestingController;
  let session: SessionStore;
  let router: Router;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes),
        provideHttpClient(
          withInterceptors([errorInterceptor, refreshInterceptor, authInterceptor]),
        ),
        provideHttpClientTesting(),
      ],
    });

    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
    session = TestBed.inject(SessionStore);
    router = TestBed.inject(Router);
  });

  afterEach(() => {
    backend.verify();
    localStorage.clear();
  });

  describe('authInterceptor', () => {
    it('attaches the access token to a gateway call', () => {
      session.setAccessToken('access-1', 900);
      http.get(PROTECTED).subscribe();

      const request = backend.expectOne(PROTECTED);
      expect(request.request.headers.get('Authorization')).toBe('Bearer access-1');
      request.flush({});
    });

    it('sends no header when there is no token', () => {
      http.get(PROTECTED).subscribe();

      const request = backend.expectOne(PROTECTED);
      expect(request.request.headers.has('Authorization')).toBe(false);
      request.flush({});
    });

    /**
     * THE WHOLE SAFEGUARD. An interceptor that attaches credentials to every
     * outgoing request eventually hands a customer bearer token to a third
     * party — an image CDN, a payment script.
     */
    it('never sends the token to another origin', () => {
      session.setAccessToken('access-1', 900);
      http.get('https://example.com/api/v1/anything').subscribe();

      const request = backend.expectOne('https://example.com/api/v1/anything');
      expect(request.request.headers.has('Authorization')).toBe(false);
      request.flush({});
    });

    /** No token exists yet at sign-in, and a stale one would only confuse. */
    it('skips the auth endpoints', () => {
      session.setAccessToken('stale-access', 900);
      http.post(CUSTOMER_AUTH.login, { email: 'a@b.c', password: 'p' }).subscribe();

      const request = backend.expectOne(CUSTOMER_AUTH.login);
      expect(request.request.headers.has('Authorization')).toBe(false);
      request.flush(TOKENS);
    });

    it('leaves a deliberately set header alone', () => {
      session.setAccessToken('access-1', 900);
      http.get(PROTECTED, { headers: { Authorization: 'Bearer chosen-by-caller' } }).subscribe();

      const request = backend.expectOne(PROTECTED);
      expect(request.request.headers.get('Authorization')).toBe('Bearer chosen-by-caller');
      request.flush({});
    });
  });

  describe('refreshInterceptor', () => {
    /**
     * THE EXPECTED RESULT'S FIRST HALF: "an expired access token is refreshed
     * transparently".
     *
     * THE SECOND ASSERTION IS THE ONE THAT PROVES THE CHAIN ORDER. The retry
     * must carry `fresh-access`, not the `stale-access` it went out with — and
     * nothing in refresh.interceptor.ts sets a header. It is correct only
     * because the retry re-enters the chain and passes through
     * authInterceptor again.
     */
    it('refreshes on a 401 and retries with the NEW token', () => {
      session.setAccessToken('stale-access', 900);
      session.writeRefreshToken('refresh-0');

      let body: unknown;
      http.get(PROTECTED).subscribe((value) => (body = value));

      // The bodiless 401 the probe measured.
      const first = backend.expectOne(PROTECTED);
      expect(first.request.headers.get('Authorization')).toBe('Bearer stale-access');
      first.flush(null, { status: 401, statusText: 'Unauthorized' });

      backend.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);

      const retry = backend.expectOne(PROTECTED);
      expect(retry.request.headers.get('Authorization')).toBe('Bearer fresh-access');
      retry.flush({ id: 'me' });

      expect(body).toEqual({ id: 'me' });
    });

    /** The expected result's second half: "a hard auth failure lands on the login page". */
    it('sends the shopper to /login when the refresh is refused', async () => {
      session.setAccessToken('stale-access', 900);
      session.writeRefreshToken('refresh-0');
      const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);

      http.get(PROTECTED).subscribe({ error: () => undefined });

      backend.expectOne(PROTECTED).flush(null, { status: 401, statusText: 'Unauthorized' });
      backend
        .expectOne(CUSTOMER_AUTH.refresh)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      expect(navigate).toHaveBeenCalledWith(
        ['/login'],
        expect.objectContaining({ queryParams: expect.objectContaining({ expired: 'true' }) }),
      );
      expect(session.accessToken()).toBeNull();
      expect(session.readRefreshToken()).toBeNull();
    });

    /**
     * ONE REFRESH FOR THREE SIMULTANEOUS 401s. The server rotates the refresh
     * token on use, so three parallel refreshes would have two of them
     * presenting a revoked token. expectOne is what fails if that regresses.
     */
    it('refreshes once for three requests failing together', () => {
      session.setAccessToken('stale-access', 900);
      session.writeRefreshToken('refresh-0');

      http.get(`${PROTECTED}?a=1`).subscribe();
      http.get(`${PROTECTED}?b=2`).subscribe();
      http.get(`${PROTECTED}?c=3`).subscribe();

      for (const suffix of ['a=1', 'b=2', 'c=3']) {
        backend
          .expectOne((r) => r.urlWithParams.endsWith(suffix))
          .flush(null, { status: 401, statusText: 'Unauthorized' });
      }

      backend.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);

      for (const suffix of ['a=1', 'b=2', 'c=3']) {
        backend.expectOne((r) => r.urlWithParams.endsWith(suffix)).flush({});
      }
    });

    /**
     * WITHOUT THIS EXCLUSION A MISTYPED PASSWORD TRIGGERS A TOKEN REFRESH, and
     * a refused refresh tries to refresh in order to refresh, for ever. The
     * probe showed the login 401 is a real application error carrying
     * INVALID_CREDENTIALS, which is why it must be left alone.
     */
    it('does not refresh when the login call itself 401s', () => {
      session.writeRefreshToken('refresh-0');

      http.post(CUSTOMER_AUTH.login, { email: 'a@b.c', password: 'wrong' }).subscribe({
        error: () => undefined,
      });

      backend.expectOne(CUSTOMER_AUTH.login).flush(
        { status: 401, code: 'INVALID_CREDENTIALS', message: 'Email or password is incorrect.' },
        { status: 401, statusText: 'Unauthorized' },
      );

      backend.expectNone(CUSTOMER_AUTH.refresh);
    });

    it('does not refresh when the refresh call itself 401s', () => {
      session.writeRefreshToken('refresh-0');

      http.post(CUSTOMER_AUTH.refresh, { refreshToken: 'refresh-0' }).subscribe({
        error: () => undefined,
      });

      backend.expectOne(CUSTOMER_AUTH.refresh).flush(null, { status: 401, statusText: 'Unauthorized' });

      backend.expectNone(CUSTOMER_AUTH.refresh);
    });

    /**
     * 403 IS A PAGE-LEVEL PROBLEM, NOT A SESSION ONE. The token is valid and
     * this action is not permitted; signing the shopper out is a strange
     * answer to "you may not do that".
     */
    it('leaves a 403 alone', () => {
      session.setAccessToken('access-1', 900);
      session.writeRefreshToken('refresh-0');

      http.get(PROTECTED).subscribe({ error: () => undefined });

      backend.expectOne(PROTECTED).flush(null, { status: 403, statusText: 'Forbidden' });

      backend.expectNone(CUSTOMER_AUTH.refresh);
      expect(session.accessToken()).toBe('access-1');
    });
  });

  describe('errorInterceptor', () => {
    it('reports the server’s own sentence', () => {
      const notifier = TestBed.inject(ErrorNotifier);

      http.get(PROTECTED).subscribe({ error: () => undefined });
      backend.expectOne(PROTECTED).flush(
        { status: 409, code: 'OUT_OF_STOCK', message: 'That item is out of stock.' },
        { status: 409, statusText: 'Conflict' },
      );

      expect(notifier.message()).toBe('That item is out of stock.');
    });

    /**
     * IT RE-THROWS, ALWAYS. Swallowing here would leave every caller's error
     * handler silent and components unable to tell success from failure.
     */
    it('still delivers the error to the caller', () => {
      let caught: unknown;
      http.get(PROTECTED).subscribe({ error: (e: unknown) => (caught = e) });

      backend.expectOne(PROTECTED).flush(null, { status: 500, statusText: 'Server Error' });

      expect(caught).toBeDefined();
    });

    /**
     * A 401 THAT WAS TRANSPARENTLY REPAIRED MUST NOT BE REPORTED. This is what
     * the ordering buys: errorInterceptor is outermost, so it sees the result
     * only after the refresh interceptor has succeeded — and a shopper should
     * never be told about a failure that was fixed before they noticed.
     */
    it('says nothing when a 401 was refreshed away', () => {
      const notifier = TestBed.inject(ErrorNotifier);
      session.setAccessToken('stale-access', 900);
      session.writeRefreshToken('refresh-0');

      http.get(PROTECTED).subscribe();

      backend.expectOne(PROTECTED).flush(null, { status: 401, statusText: 'Unauthorized' });
      backend.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);
      backend.expectOne(PROTECTED).flush({ id: 'me' });

      expect(notifier.message()).toBeNull();
    });

    /** And it DOES report when the refresh could not save it. */
    it('reports the session notice when the refresh fails', async () => {
      const notifier = TestBed.inject(ErrorNotifier);
      vi.spyOn(router, 'navigate').mockResolvedValue(true);
      session.setAccessToken('stale-access', 900);
      session.writeRefreshToken('refresh-0');

      http.get(PROTECTED).subscribe({ error: () => undefined });

      backend.expectOne(PROTECTED).flush(null, { status: 401, statusText: 'Unauthorized' });
      backend
        .expectOne(CUSTOMER_AUTH.refresh)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      expect(notifier.message()).toBe(SESSION_OVER);
    });
  });
});

/**
 * THE ORDER AS THE APPLICATION ACTUALLY REGISTERS IT — TASK-122.
 *
 * Everything above registers its own `withInterceptors([...])`, which is right
 * for testing each interceptor's behaviour and WRONG for testing the order:
 * those tests would keep passing after app.config.ts reordered the chain,
 * because they declare the order they then verify. That is testing the spec's
 * own setup, the same vacuity corrected in app.routes.spec.ts.
 *
 * So this block takes `appConfig.providers` and asserts the one claim that
 * depends on the real ordering: the retry carries the REFRESHED token, which
 * is true only when authInterceptor sits innermost. Moving it ahead of
 * refreshInterceptor leaves the retry bearing the stale token and fails here.
 *
 * provideHttpClientTesting() AFTER appConfig's own provideHttpClient is
 * deliberate — the later provider wins, so the real chain runs against a
 * mock backend rather than fetch. And provideSessionRestore() does fire its
 * initializer, which is why localStorage is cleared BEFORE the TestBed is
 * configured: with a token present, restore() would issue a real refresh that
 * no expectation accounts for.
 */
describe('the chain as app.config registers it', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });
  });

  afterEach(() => {
    TestBed.inject(HttpTestingController).verify();
    localStorage.clear();
  });

  it('puts authInterceptor innermost, so the retry carries the fresh token', () => {
    const session = TestBed.inject(SessionStore);
    const backend = TestBed.inject(HttpTestingController);
    const http = TestBed.inject(HttpClient);

    session.setAccessToken('stale-access', 900);
    session.writeRefreshToken('refresh-0');

    http.get(PROTECTED).subscribe();

    backend.expectOne(PROTECTED).flush(null, { status: 401, statusText: 'Unauthorized' });
    backend.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);

    const retry = backend.expectOne(PROTECTED);
    expect(retry.request.headers.get('Authorization')).toBe('Bearer fresh-access');
    retry.flush({});
  });

  /**
   * And that errorInterceptor is OUTERMOST: a repaired 401 must not be
   * reported. If it ran inside the refresh interceptor it would see the
   * original failure and tell the shopper about a problem that no longer
   * exists.
   */
  it('puts errorInterceptor outermost, so a repaired 401 is never reported', () => {
    const session = TestBed.inject(SessionStore);
    const backend = TestBed.inject(HttpTestingController);
    const http = TestBed.inject(HttpClient);
    const notifier = TestBed.inject(ErrorNotifier);

    session.setAccessToken('stale-access', 900);
    session.writeRefreshToken('refresh-0');

    http.get(PROTECTED).subscribe();

    backend.expectOne(PROTECTED).flush(null, { status: 401, statusText: 'Unauthorized' });
    backend.expectOne(CUSTOMER_AUTH.refresh).flush(TOKENS);
    backend.expectOne(PROTECTED).flush({});

    expect(notifier.message()).toBeNull();
  });
});
