import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { API_BASE_URL, INTERNAL_AUTH } from './api.config';
import { authInterceptor } from './auth.interceptor';
import { PermissionService } from './permission.service';
import { SessionStore } from './session.store';
import { ADMIN_TOKEN, CATALOG_TOKEN, CHANGE_TOKEN } from './test-tokens';

/**
 * That dashboard calls carry the token and nothing else does — TASK-140.
 *
 * THE ORIGIN CHECK IS THE ONE THAT MATTERS. An interceptor attaching
 * credentials to every outgoing request will eventually attach them to a
 * third-party URL and hand an internal bearer token to someone else's server.
 * That test is first, and it asserts absence — which is the only way to catch
 * it, since a leaking interceptor passes every "is the header set?" test ever
 * written.
 */
describe('authInterceptor', () => {
  let http: HttpClient;
  let backend: HttpTestingController;
  let session: SessionStore;

  beforeEach(() => {
    sessionStorage.clear();

    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
      ],
    });

    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
    session = TestBed.inject(SessionStore);
  });

  afterEach(() => {
    backend.verify();
    sessionStorage.clear();
  });

  function signIn(token = ADMIN_TOKEN): void {
    session.write({
      accessToken: token,
      refreshToken: 'refresh-abc',
      expiresAt: Date.now() + 900_000,
      mustChangePassword: false,
    });
  }

  it('attaches the session token to gateway requests', () => {
    signIn();

    http.get(`${API_BASE_URL}/api/v1/internal/users`).subscribe();

    const request = backend.expectOne(`${API_BASE_URL}/api/v1/internal/users`);
    expect(request.request.headers.get('Authorization')).toBe(`Bearer ${ADMIN_TOKEN}`);
    request.flush([]);
  });

  /** THE ASSERTION THIS FILE EXISTS FOR. */
  it('never sends the token to another origin', () => {
    signIn();

    http.get('https://someone-elses-api.example.com/data').subscribe();

    const request = backend.expectOne('https://someone-elses-api.example.com/data');
    expect(request.request.headers.has('Authorization')).toBe(false);
    request.flush({});
  });

  it('sends no token on the login request', () => {
    signIn();

    http.post(INTERNAL_AUTH.login, { username: 'admin', password: 'x' }).subscribe();

    const request = backend.expectOne(INTERNAL_AUTH.login);
    expect(request.request.headers.has('Authorization')).toBe(false);
    request.flush({});
  });

  /**
   * AuthService.changePassword sets the scoped password-change token by hand,
   * and that is deliberately NOT the session token. Overwriting it would send
   * the wrong credential to the one endpoint that needs the other.
   */
  it('leaves an explicitly set Authorization header alone', () => {
    signIn();

    http
      .post(INTERNAL_AUTH.password, {}, { headers: { Authorization: `Bearer ${CHANGE_TOKEN}` } })
      .subscribe();

    const request = backend.expectOne(INTERNAL_AUTH.password);
    expect(request.request.headers.get('Authorization')).toBe(`Bearer ${CHANGE_TOKEN}`);
    request.flush(null);
  });

  it('sends no header when signed out', () => {
    http.get(`${API_BASE_URL}/api/v1/internal/users`).subscribe();

    const request = backend.expectOne(`${API_BASE_URL}/api/v1/internal/users`);
    expect(request.request.headers.has('Authorization')).toBe(false);
    request.flush([]);
  });

  describe('a 401 on a dashboard call', () => {
    /**
     * REWRITTEN FOR TASK-141, and the old version failing was the correct
     * outcome. It asserted that a 401 signed the user out immediately — which
     * is what TASK-140 did, and which meant every session ended after the
     * access token's 15 minutes while a 12-hour refresh token sat unused.
     * Now a 401 tries a refresh first and only signs out if that also fails.
     */
    it('refreshes and retries the original request, transparently', () => {
      signIn();
      TestBed.inject(PermissionService).grant(['user:read']);
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      let received: unknown = null;
      http.get(`${API_BASE_URL}/api/v1/internal/users`).subscribe({ next: (body) => (received = body) });

      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      backend.expectOne(INTERNAL_AUTH.refresh).flush({
        accessToken: CATALOG_TOKEN,
        refreshToken: 'rotated-refresh',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });

      // The original request is reissued, and the caller never saw the 401.
      const retry = backend.expectOne(`${API_BASE_URL}/api/v1/internal/users`);
      retry.flush([{ id: 'x' }]);

      expect(received).toEqual([{ id: 'x' }]);
      expect(navigate).not.toHaveBeenCalled();
      expect(session.read()?.refreshToken).toBe('rotated-refresh');
    });

    /**
     * THE RETRY MUST CARRY THE NEW TOKEN. Rebuilding from the outgoing request
     * would reuse the stale bearer, 401 again, and look exactly like a refresh
     * that had not worked.
     */
    it('retries with the refreshed token, not the stale one', () => {
      signIn();
      vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      http.get(`${API_BASE_URL}/api/v1/internal/users`).subscribe({ error: () => undefined });

      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      backend.expectOne(INTERNAL_AUTH.refresh).flush({
        accessToken: CATALOG_TOKEN,
        refreshToken: 'rotated-refresh',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });

      const retry = backend.expectOne(`${API_BASE_URL}/api/v1/internal/users`);
      expect(retry.request.headers.get('Authorization')).toBe(`Bearer ${CATALOG_TOKEN}`);
      retry.flush([]);
    });

    /**
     * REFRESH RE-READS PERMISSIONS FROM THE DATABASE, which is the mechanism
     * behind TASK-141's expected result: a role whose permissions changed
     * reaches its members on their next refresh. Here the new token carries
     * CATALOG_MANAGER's set where the old carried ADMIN's.
     */
    it('adopts the permissions the refreshed token carries', () => {
      signIn();
      TestBed.inject(PermissionService).grant(['user:read', 'user:create']);
      vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      http.get(`${API_BASE_URL}/api/v1/internal/users`).subscribe({ error: () => undefined });
      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      backend.expectOne(INTERNAL_AUTH.refresh).flush({
        accessToken: CATALOG_TOKEN,
        refreshToken: 'rotated-refresh',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });
      backend.expectOne(`${API_BASE_URL}/api/v1/internal/users`).flush([]);

      expect(TestBed.inject(PermissionService).all()).toEqual(['inventory:read', 'product:read']);
    });

    /** When the refresh token is dead too, the session genuinely is over. */
    it('signs out when the refresh is refused', () => {
      signIn();
      TestBed.inject(PermissionService).grant(['user:read']);
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      http.get(`${API_BASE_URL}/api/v1/internal/users`).subscribe({ error: () => undefined });
      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      backend
        .expectOne(INTERNAL_AUTH.refresh)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      expect(session.read()).toBeNull();
      expect(TestBed.inject(PermissionService).all()).toEqual([]);
      expect(navigate).toHaveBeenCalledWith(['/login'], { queryParams: { expired: 'true' } });
    });

    /**
     * NO RECURSION. The retry goes back through this interceptor, so without
     * excluding the refresh endpoint a failing refresh would try to refresh in
     * order to refresh, for ever. backend.verify() in afterEach is what proves
     * only one refresh was attempted.
     */
    it('does not try to refresh the refresh call itself', () => {
      signIn();
      vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      http.post(INTERNAL_AUTH.refresh, { refreshToken: 'x' }).subscribe({ error: () => undefined });

      backend.expectOne(INTERNAL_AUTH.refresh).flush(null, { status: 401, statusText: 'Unauthorized' });

      expect(session.read()).toBeNull();
    });

    /**
     * ONE REFRESH FOR CONCURRENT FAILURES, and this is the test for the
     * sharing in AuthService.refresh. The server ROTATES the refresh token, so
     * three simultaneous refreshes would mean two presenting a revoked one —
     * and the user signed out by the very mechanism meant to keep them in.
     */
    it('fires a single refresh when several requests fail together', () => {
      signIn();
      vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      http.get(`${API_BASE_URL}/api/v1/internal/users`).subscribe({ error: () => undefined });
      http.get(`${API_BASE_URL}/api/v1/internal/roles`).subscribe({ error: () => undefined });

      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });
      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/roles`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      // Exactly one — expectOne throws if there are two.
      backend.expectOne(INTERNAL_AUTH.refresh).flush({
        accessToken: CATALOG_TOKEN,
        refreshToken: 'rotated-refresh',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });

      backend.expectOne(`${API_BASE_URL}/api/v1/internal/users`).flush([]);
      backend.expectOne(`${API_BASE_URL}/api/v1/internal/roles`).flush([]);
    });

    /** With no refresh token at all there is nothing to try. */
    it('signs out immediately when there is no refresh token', () => {
      session.write({
        accessToken: ADMIN_TOKEN,
        refreshToken: null,
        expiresAt: Date.now() + 900_000,
        mustChangePassword: false,
      });
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      http.get(`${API_BASE_URL}/api/v1/internal/users`).subscribe({ error: () => undefined });
      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      expect(navigate).toHaveBeenCalledWith(['/login'], { queryParams: { expired: 'true' } });
    });

    /**
     * 403 IS A PAGE PROBLEM, NOT A SESSION ONE. The token is valid and the
     * user lacks this permission; signing them out would be a strange answer
     * to "you may not do that".
     */
    it('leaves the session alone on a 403', () => {
      signIn();
      TestBed.inject(PermissionService).grant(['user:read']);
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      http.post(`${API_BASE_URL}/api/v1/internal/users`, {}).subscribe({ error: () => undefined });

      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 403, statusText: 'Forbidden' });

      expect(session.read()).not.toBeNull();
      expect(TestBed.inject(PermissionService).all()).toEqual(['user:read']);
      expect(navigate).not.toHaveBeenCalled();
    });

    /** A failed sign-in is not an expired session; LoginPage shows the message. */
    it('does not redirect on a failed login', () => {
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      http.post(INTERNAL_AUTH.login, {}).subscribe({ error: () => undefined });

      backend.expectOne(INTERNAL_AUTH.login).flush(null, { status: 401, statusText: 'Unauthorized' });

      expect(navigate).not.toHaveBeenCalled();
    });

    /**
     * The error still reaches the caller, so a page can say what happened.
     *
     * Only once the refresh has also failed — before TASK-141 the 401 went
     * straight through, and now it is retried first, so this drives the whole
     * path rather than the first hop.
     */
    it('rethrows once the refresh has also failed', () => {
      signIn();
      vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      let seen: number | null = null;
      http
        .get(`${API_BASE_URL}/api/v1/internal/users`)
        .subscribe({ error: (error: { status: number }) => (seen = error.status) });

      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });
      backend
        .expectOne(INTERNAL_AUTH.refresh)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      expect(seen).toBe(401);
    });
  });
});
