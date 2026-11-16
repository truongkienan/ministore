import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { INTERNAL_AUTH } from '../core/api.config';
import { PermissionService } from '../core/permission.service';
import { SessionStore } from '../core/session.store';
import { ADMIN_TOKEN, CHANGE_TOKEN } from '../core/test-tokens';
import { LoginPage } from './login-page';

/**
 * That an internal user logs in — TASK-138's expected result, first half.
 *
 * THE SECOND HALF, "a customer account is rejected at the dashboard login", is
 * the `rejected` case below and nothing more is needed. InternalLoginService
 * looks the username up in internal_users and nowhere else, so a customer is
 * not found and comes back as the same InvalidCredentialsException as a typo.
 * There is no customer-specific branch to test because there is no
 * customer-specific behaviour — the separation holds by construction, through
 * separate tables, separate services and separate signing keys.
 */
describe('LoginPage', () => {
  let fixture: ComponentFixture<LoginPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;
  let navigate: ReturnType<typeof vi.spyOn>;

  beforeEach(async () => {
    sessionStorage.clear();

    await TestBed.configureTestingModule({
      imports: [LoginPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();

    http = TestBed.inject(HttpTestingController);
    navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

    fixture = TestBed.createComponent(LoginPage);
    await fixture.whenStable();
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  });

  afterEach(() => {
    http.verify();
    sessionStorage.clear();
  });

  function fill(username: string, password: string): void {
    const usernameInput = dom.querySelector<HTMLInputElement>('#inputUsername')!;
    const passwordInput = dom.querySelector<HTMLInputElement>('#inputPassword')!;

    usernameInput.value = username;
    usernameInput.dispatchEvent(new Event('input'));
    passwordInput.value = password;
    passwordInput.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  function submit(): void {
    dom.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    fixture.detectChanges();
  }

  describe('the ported template', () => {
    /**
     * USERNAME, NOT EMAIL. InternalLoginRequest takes `username`; the
     * template's type="email" field would have the browser reject the
     * perfectly valid username "admin" before any request was made.
     */
    it('asks for a username rather than an email address', () => {
      const field = dom.querySelector<HTMLInputElement>('#inputUsername');

      expect(field).toBeTruthy();
      expect(field!.type).toBe('text');
      expect(dom.querySelector('#inputEmailAddress')).toBeNull();
      expect(dom.querySelector('input[type="email"]')).toBeNull();
    });

    /**
     * NO SIGN-UP LINK. There is no self-registration into the internal domain
     * — internal accounts are created by an administrator — and the template's
     * link pointed at register.html. Leaving it would advertise a route that
     * must never exist for employees.
     */
    it('offers no way to register an internal account', () => {
      const text = dom.textContent ?? '';

      expect(text).not.toContain('Sign up');
      expect(dom.querySelector('a[href*="register"]')).toBeNull();
      expect(text).toContain('Internal accounts are created by an administrator');
    });

    /** The "Remember password" checkbox would have nothing to change. */
    it('offers no remember-password checkbox', () => {
      expect(dom.querySelector('#rememberPasswordCheck')).toBeNull();
      expect(dom.querySelector('input[type="checkbox"]')).toBeNull();
    });

    /** The template's own authentication layout, already in the stylesheet. */
    it('renders on the authentication layout rather than the dashboard shell', () => {
      expect(dom.querySelector('#layoutAuthentication')).toBeTruthy();
      expect(dom.querySelector('#layoutSidenav')).toBeNull();
      expect(dom.querySelector('app-sidenav')).toBeNull();
    });
  });

  describe('a successful sign-in', () => {
    it('posts the credentials and goes to the dashboard', () => {
      fill('admin', 'correct-horse-battery');
      submit();

      const request = http.expectOne(INTERNAL_AUTH.login);
      expect(request.request.body).toEqual({
        username: 'admin',
        password: 'correct-horse-battery',
      });

      request.flush({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'refresh-abc',
        tokenType: 'Bearer',
        expiresIn: 900,
        mustChangePassword: false,
      });
      fixture.detectChanges();

      expect(navigate).toHaveBeenCalledWith(['/']);
      expect(TestBed.inject(PermissionService).has('order:read')).toBe(true);
    });
  });

  describe('an account that must change its password', () => {
    /**
     * THE FIRST LOGIN ON ANY FRESH DATABASE lands here, not on the dashboard.
     * BootstrapAdminRunner creates the only internal user with
     * must_change_password TRUE.
     */
    it('goes to the change-password page, never to the dashboard', () => {
      fill('admin', 'the-bootstrap-password');
      submit();

      http.expectOne(INTERNAL_AUTH.login).flush({
        accessToken: CHANGE_TOKEN,
        refreshToken: null,
        tokenType: 'Bearer',
        expiresIn: 300,
        mustChangePassword: true,
      });
      fixture.detectChanges();

      expect(navigate).toHaveBeenCalledWith(['/change-password']);
      expect(navigate).not.toHaveBeenCalledWith(['/']);
    });
  });

  describe('a refused sign-in', () => {
    /**
     * A customer's credentials take this path, and so do a wrong password, an
     * unknown username and a locked account — one message for all four, which
     * is what keeps them indistinguishable.
     */
    it('shows the server’s message and stays put', () => {
      fill('a.customer@example.com', 'their-storefront-password');
      submit();

      http.expectOne(INTERNAL_AUTH.login).flush(
        { code: 'INVALID_CREDENTIALS', message: 'Username or password is incorrect.' },
        { status: 401, statusText: 'Unauthorized' },
      );
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent?.trim()).toBe(
        'Username or password is incorrect.',
      );
      expect(navigate).not.toHaveBeenCalled();
    });

    /**
     * Nothing stored, nothing granted.
     *
     * SEEDED WITH A STALE SESSION FIRST, because without one this test passes
     * whether or not the failure path clears anything — breaking the clear in
     * AuthService.reject left the unseeded version green. The claim worth
     * making is that a refused login leaves no usable session, which needs a
     * session to have been there.
     */
    it('leaves no session behind', () => {
      TestBed.inject(SessionStore).write({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'stale-refresh',
        expiresAt: Date.now() + 900_000,
        mustChangePassword: false,
      });

      fill('a.customer@example.com', 'their-storefront-password');
      submit();

      http
        .expectOne(INTERNAL_AUTH.login)
        .flush({ message: 'no' }, { status: 401, statusText: 'Unauthorized' });
      fixture.detectChanges();

      expect(TestBed.inject(SessionStore).read()).toBeNull();
      expect(sessionStorage.length).toBe(0);
      expect(TestBed.inject(PermissionService).all()).toEqual([]);
    });

    /** The password field clears so a retype is not appended to a stale value. */
    it('clears the password field', () => {
      fill('admin', 'wrong');
      submit();

      http
        .expectOne(INTERNAL_AUTH.login)
        .flush({ message: 'no' }, { status: 401, statusText: 'Unauthorized' });
      fixture.detectChanges();

      expect(dom.querySelector<HTMLInputElement>('#inputPassword')!.value).toBe('');
      expect(dom.querySelector<HTMLInputElement>('#inputUsername')!.value).toBe('admin');
    });
  });

  describe('validation', () => {
    /**
     * An empty submit must say something. Angular shows nothing for an
     * untouched invalid control, so without markAllAsTouched the button would
     * appear to do nothing at all.
     */
    it('reports both missing fields rather than silently doing nothing', () => {
      submit();

      // http.verify() in afterEach confirms no request was attempted.
      expect(dom.textContent).toContain('A username is required.');
      expect(dom.textContent).toContain('A password is required.');
    });

    it('makes no request when only the username is given', () => {
      fill('admin', '');
      submit();

      expect(dom.textContent).toContain('A password is required.');
      expect(navigate).not.toHaveBeenCalled();
    });
  });
});
