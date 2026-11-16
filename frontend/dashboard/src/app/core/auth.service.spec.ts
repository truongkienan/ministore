import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { INTERNAL_AUTH } from './api.config';
import { AuthService, LoginOutcome } from './auth.service';
import { PermissionService } from './permission.service';
import { SessionStore } from './session.store';
import { ADMIN_TOKEN, CATALOG_TOKEN, CHANGE_TOKEN } from './test-tokens';

/**
 * The three things a login can do — TASK-138.
 *
 * ON THE CUSTOMER-ACCOUNT HALF OF THE EXPECTED RESULT: there is no test here
 * that submits a customer's credentials, because there is nothing in this code
 * for such a test to exercise. InternalLoginService looks the username up in
 * internal_users and nowhere else, so a customer is simply not found and comes
 * back as InvalidCredentialsException — the same 401 as a typo, deliberately.
 * The `rejected` tests below ARE that path; asserting it separately would only
 * assert that a mock returns what the mock was told to return. Confirming it
 * against the running services is a live probe, recorded as such.
 */
describe('AuthService', () => {
  let auth: AuthService;
  let http: HttpTestingController;
  let session: SessionStore;
  let permissions: PermissionService;

  beforeEach(() => {
    sessionStorage.clear();

    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });

    auth = TestBed.inject(AuthService);
    http = TestBed.inject(HttpTestingController);
    session = TestBed.inject(SessionStore);
    permissions = TestBed.inject(PermissionService);
  });

  afterEach(() => {
    http.verify();
    sessionStorage.clear();
  });

  function login(username = 'admin', password = 'correct-horse-battery'): LoginOutcome[] {
    const outcomes: LoginOutcome[] = [];
    auth.login(username, password).subscribe((outcome) => outcomes.push(outcome));
    return outcomes;
  }

  describe('a successful login', () => {
    it('stores the session and grants the token’s permissions', () => {
      const outcomes = login();

      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'refresh-abc',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });

      expect(outcomes).toEqual([{ kind: 'authenticated' }]);
      expect(session.read()?.accessToken).toBe(ADMIN_TOKEN);
      expect(session.read()?.refreshToken).toBe('refresh-abc');
      expect(permissions.all()).toEqual([
        'customer:read',
        'inventory:read',
        'order:read',
        'product:read',
      ]);
    });

    /**
     * THE PERMISSIONS COME FROM THE TOKEN, not from anywhere else — which is
     * the whole of what TASK-138 changes about TASK-137's behaviour. A
     * different account must produce a different set, or the hard-coded
     * placeholder has effectively survived its own deletion.
     */
    it('grants a different set for a different account', () => {
      login('catalog.manager');

      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: CATALOG_TOKEN,
        refreshToken: 'refresh-def',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });

      expect(permissions.all()).toEqual(['inventory:read', 'product:read']);
      expect(permissions.has('order:read')).toBe(false);
      expect(permissions.has('customer:read')).toBe(false);
    });

    it('sends the username and password as the backend’s DTO expects', () => {
      login('admin', 'secret-value-here');

      const request = http.expectOne(INTERNAL_AUTH.login);
      expect(request.request.method).toBe('POST');
      expect(request.request.body).toEqual({
        username: 'admin',
        password: 'secret-value-here',
      });

      request.flush({ accessToken: ADMIN_TOKEN, refreshToken: 'r', tokenType: 'Bearer', expiresIn: 900, mustChangePassword: false });
    });

    it('turns expiresIn seconds into an absolute expiry', () => {
      const before = Date.now();
      login();

      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'r',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });

      const expiresAt = session.read()!.expiresAt;
      expect(expiresAt).toBeGreaterThanOrEqual(before + 900_000);
      expect(expiresAt).toBeLessThanOrEqual(Date.now() + 900_000);
      expect(session.isValid()).toBe(true);
    });

    it('records the username for the topnav', () => {
      login();

      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'r',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });

      expect(auth.username()).toBe('admin');
      expect(auth.isSignedIn()).toBe(true);
    });
  });

  describe('a login that must change its password', () => {
    /**
     * THE PATH EVERY FRESH DATABASE TAKES. BootstrapAdminRunner creates the
     * first administrator with must_change_password TRUE, and nothing seeds
     * another internal user, so this is the first login anyone ever performs.
     */
    it('reports password-change-required rather than authenticated', () => {
      const outcomes = login();

      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: CHANGE_TOKEN,
        refreshToken: null,
        tokenType: 'Bearer',
        expiresIn: 300,
        mustChangePassword: true,
      });

      expect(outcomes).toEqual([{ kind: 'password-change-required' }]);
    });

    /**
     * NO PERMISSIONS ARE GRANTED, and this is the assertion that keeps the
     * shell out of a state where it renders empty and 401s on every request.
     * The token carries no perms, so granting it would flip isLoaded's meaning
     * from "signed in" to "tried to sign in".
     */
    it('grants nothing and does not count as signed in', () => {
      login();

      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: CHANGE_TOKEN,
        refreshToken: null,
        tokenType: 'Bearer',
        expiresIn: 300,
        mustChangePassword: true,
      });

      expect(permissions.all()).toEqual([]);
      expect(auth.isSignedIn()).toBe(false);
    });

    it('stores the scoped token so the change-password page can use it', () => {
      login();

      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: CHANGE_TOKEN,
        refreshToken: null,
        tokenType: 'Bearer',
        expiresIn: 300,
        mustChangePassword: true,
      });

      expect(session.read()?.accessToken).toBe(CHANGE_TOKEN);
      expect(session.read()?.mustChangePassword).toBe(true);
      expect(session.read()?.refreshToken).toBeNull();
    });
  });

  describe('a refused login', () => {
    /**
     * This covers a wrong password, an unknown username, a locked or inactive
     * account AND a customer account. InternalLoginService answers all four
     * with the same InvalidCredentialsException, on purpose — it even hashes a
     * password it has no account for so the response timing matches.
     */
    it('surfaces the server’s message', () => {
      const outcomes = login('a.customer@example.com');

      http.expectOne(INTERNAL_AUTH.login).flush(
        {
          timestamp: '2026-11-16T10:00:00Z',
          status: 401,
          code: 'INVALID_CREDENTIALS',
          message: 'Username or password is incorrect.',
          path: '/api/v1/auth/internal/login',
          correlationId: 'abc',
        },
        { status: 401, statusText: 'Unauthorized' },
      );

      expect(outcomes).toEqual([
        { kind: 'rejected', message: 'Username or password is incorrect.' },
      ]);
    });

    /**
     * NOTHING IS STORED — and the first version of this test could not tell.
     *
     * It ran with an empty store, so "expect nothing stored" passed whether or
     * not the failure path cleared anything. Deleting the clear from reject()
     * left it green; only `clears a previous session` below caught the break.
     * Seeding a stale session first is what gives it force: the assertion is
     * that a refused login leaves no USABLE session, which is only meaningful
     * when there was one to leave.
     */
    it('stores nothing and grants nothing', () => {
      session.write({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'stale-refresh',
        expiresAt: Date.now() + 900_000,
        mustChangePassword: false,
      });

      login();

      http
        .expectOne(INTERNAL_AUTH.login)
        .flush({ code: 'INVALID_CREDENTIALS', message: 'no' }, { status: 401, statusText: 'Unauthorized' });

      expect(session.read()).toBeNull();
      expect(sessionStorage.length).toBe(0);
      expect(permissions.all()).toEqual([]);
      expect(auth.username()).toBeNull();
    });

    /** A dead gateway is a different problem and deserves a different message. */
    it('distinguishes an unreachable server from a bad password', () => {
      const outcomes = login();

      http
        .expectOne(INTERNAL_AUTH.login)
        .error(new ProgressEvent('error'), { status: 0, statusText: 'Unknown Error' });

      expect(outcomes[0]).toEqual({
        kind: 'rejected',
        message: 'Could not reach the server. Check that the API gateway is running.',
      });
    });

    it('falls back to a generic message when the body carries none', () => {
      const outcomes = login();

      http.expectOne(INTERNAL_AUTH.login).flush(null, { status: 500, statusText: 'Server Error' });

      expect(outcomes[0]).toEqual({ kind: 'rejected', message: 'Sign-in failed. Try again.' });
    });

    /** A refused login must not leave an earlier session usable. */
    it('clears a previous session', () => {
      login();
      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'r',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });
      expect(session.read()).not.toBeNull();

      login('someone.else');
      http.expectOne(INTERNAL_AUTH.login).flush({ message: 'no' }, { status: 401, statusText: 'Unauthorized' });

      expect(session.read()).toBeNull();
      expect(permissions.all()).toEqual([]);
    });
  });

  describe('changing a forced password', () => {
    beforeEach(() => {
      login();
      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: CHANGE_TOKEN,
        refreshToken: null,
        tokenType: 'Bearer',
        expiresIn: 300,
        mustChangePassword: true,
      });
    });

    it('posts the new password with the scoped token as a bearer', () => {
      const results: { ok: boolean }[] = [];
      auth.changePassword('a-much-longer-password').subscribe((result) => results.push(result));

      const request = http.expectOne(INTERNAL_AUTH.password);
      expect(request.request.method).toBe('POST');
      expect(request.request.body).toEqual({ newPassword: 'a-much-longer-password' });
      expect(request.request.headers.get('Authorization')).toBe(`Bearer ${CHANGE_TOKEN}`);

      request.flush(null, { status: 204, statusText: 'No Content' });
      expect(results).toEqual([{ ok: true }]);
    });

    /**
     * The session is cleared on success, because the endpoint answers 204 with
     * no body — there is no new token — and the change-password token never
     * carried the roles and perms the shell needs. A fresh login is the only
     * way to pick them up.
     */
    it('clears the session so the user signs in properly', () => {
      auth.changePassword('a-much-longer-password').subscribe();
      http.expectOne(INTERNAL_AUTH.password).flush(null, { status: 204, statusText: 'No Content' });

      expect(session.read()).toBeNull();
      expect(permissions.all()).toEqual([]);
    });

    it('keeps the session when the change is refused', () => {
      const results: { ok: boolean; message?: string }[] = [];
      auth.changePassword('too-short').subscribe((result) => results.push(result));

      http.expectOne(INTERNAL_AUTH.password).flush(
        { code: 'VALIDATION_FAILED', message: 'New password is required' },
        { status: 400, statusText: 'Bad Request' },
      );

      expect(results[0].ok).toBe(false);
      expect(results[0].message).toBe('New password is required');
      // Still there — the user gets to try again inside their five minutes.
      expect(session.read()?.accessToken).toBe(CHANGE_TOKEN);
    });
  });

  it('refuses to change a password with no session at all', () => {
    const results: { ok: boolean; message?: string }[] = [];
    auth.changePassword('whatever-length').subscribe((result) => results.push(result));

    // No request is made, which http.verify() in afterEach confirms.
    expect(results[0].ok).toBe(false);
    expect(results[0].message).toContain('expired');
  });

  describe('signing out', () => {
    beforeEach(() => {
      login();
      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'refresh-abc',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });
    });

    it('revokes the refresh token server-side', () => {
      auth.logout().subscribe();

      const request = http.expectOne(INTERNAL_AUTH.logout);
      expect(request.request.body).toEqual({ refreshToken: 'refresh-abc' });
      request.flush(null, { status: 204, statusText: 'No Content' });
    });

    it('clears everything locally', () => {
      auth.logout().subscribe();
      http.expectOne(INTERNAL_AUTH.logout).flush(null, { status: 204, statusText: 'No Content' });

      expect(session.read()).toBeNull();
      expect(sessionStorage.length).toBe(0);
      expect(permissions.all()).toEqual([]);
      expect(auth.username()).toBeNull();
      expect(auth.isSignedIn()).toBe(false);
    });

    /**
     * THE LOCAL CLEAR DOES NOT DEPEND ON THE REVOKE SUCCEEDING. A user who
     * presses Sign out must end up signed out; leaving them inside the
     * dashboard because a request failed is the worst possible reading of
     * "that did not go through".
     */
    it('signs out locally even when the revoke fails', () => {
      const completed: boolean[] = [];
      auth.logout().subscribe(() => completed.push(true));

      http
        .expectOne(INTERNAL_AUTH.logout)
        .error(new ProgressEvent('error'), { status: 500, statusText: 'Server Error' });

      expect(completed).toEqual([true]);
      expect(session.read()).toBeNull();
      expect(permissions.all()).toEqual([]);
    });
  });

  describe('restoring a session on start', () => {
    /** What makes F5 keep you signed in rather than showing an empty sidenav. */
    it('grants the stored token’s permissions', () => {
      session.write({
        accessToken: CATALOG_TOKEN,
        refreshToken: 'r',
        expiresAt: Date.now() + 900_000,
        mustChangePassword: false,
      });

      auth.restore();

      expect(permissions.all()).toEqual(['inventory:read', 'product:read']);
      expect(auth.username()).toBe('catalog.manager');
    });

    it('does nothing when there is no session', () => {
      auth.restore();

      expect(permissions.all()).toEqual([]);
      expect(auth.username()).toBeNull();
    });

    it('clears an expired session rather than restoring it', () => {
      session.write({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'r',
        expiresAt: Date.now() - 1_000,
        mustChangePassword: false,
      });

      auth.restore();

      expect(permissions.all()).toEqual([]);
      expect(session.read()).toBeNull();
    });

    /**
     * A password-change session is not a dashboard session. Restoring it would
     * put the user in the shell holding a token that opens nothing.
     */
    it('clears a password-change session rather than restoring it', () => {
      session.write({
        accessToken: CHANGE_TOKEN,
        refreshToken: null,
        expiresAt: Date.now() + 300_000,
        mustChangePassword: true,
      });

      auth.restore();

      expect(permissions.all()).toEqual([]);
      expect(session.read()).toBeNull();
    });
  });

  /** The gateway, never a service port. */
  it('addresses the gateway rather than internal-identity-service directly', () => {
    expect(INTERNAL_AUTH.login).toBe('http://localhost:8090/api/v1/auth/internal/login');
    expect(INTERNAL_AUTH.login).not.toContain('8092');
  });
});
