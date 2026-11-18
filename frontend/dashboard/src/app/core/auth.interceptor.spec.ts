import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { API_BASE_URL, INTERNAL_AUTH } from './api.config';
import { authInterceptor } from './auth.interceptor';
import { PermissionService } from './permission.service';
import { SessionStore } from './session.store';
import { ADMIN_TOKEN, CHANGE_TOKEN } from './test-tokens';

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
     * Without this the page simply stops working: requests fail, the sidenav
     * still shows everything the stale permission set allowed, and nothing
     * navigates — the route guard only runs on navigation, and the user is
     * not navigating.
     */
    it('clears the session and goes to the login page', () => {
      signIn();
      TestBed.inject(PermissionService).grant(['user:read']);
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      http.get(`${API_BASE_URL}/api/v1/internal/users`).subscribe({ error: () => undefined });

      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      expect(session.read()).toBeNull();
      expect(TestBed.inject(PermissionService).all()).toEqual([]);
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

    /** The error still reaches the caller, so a page can say what happened. */
    it('rethrows rather than swallowing', () => {
      signIn();
      vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      let seen: number | null = null;
      http
        .get(`${API_BASE_URL}/api/v1/internal/users`)
        .subscribe({ error: (error: { status: number }) => (seen = error.status) });

      backend
        .expectOne(`${API_BASE_URL}/api/v1/internal/users`)
        .flush(null, { status: 401, statusText: 'Unauthorized' });

      expect(seen).toBe(401);
    });
  });
});
