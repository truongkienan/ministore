import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { INTERNAL_AUTH } from '../core/api.config';
import { SessionStore } from '../core/session.store';
import { CHANGE_TOKEN } from '../core/test-tokens';
import { ChangePasswordPage } from './change-password-page';

/**
 * The forced password change — TASK-138.
 *
 * THIS PAGE IS WHY TASK-138 IS DEMONSTRABLE ON A FRESH DATABASE. The only
 * internal user that exists is BootstrapAdminRunner's, created with
 * must_change_password TRUE, so the path through here is the first one anyone
 * walks. Without it the task's own expected result would need an UPDATE on
 * internal_users run by hand.
 */
describe('ChangePasswordPage', () => {
  let fixture: ComponentFixture<ChangePasswordPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;
  let navigate: ReturnType<typeof vi.spyOn>;

  /** Puts a password-change session in place, as a forced login would. */
  function givenAPasswordChangeSession(): void {
    sessionStorage.setItem(
      'ministore.dashboard.session',
      JSON.stringify({
        accessToken: CHANGE_TOKEN,
        refreshToken: null,
        expiresAt: Date.now() + 300_000,
        mustChangePassword: true,
      }),
    );
  }

  async function render(): Promise<void> {
    await TestBed.configureTestingModule({
      imports: [ChangePasswordPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();

    http = TestBed.inject(HttpTestingController);
    navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

    fixture = TestBed.createComponent(ChangePasswordPage);
    await fixture.whenStable();
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  }

  beforeEach(() => {
    sessionStorage.clear();
    TestBed.resetTestingModule();
  });

  afterEach(() => {
    http.verify();
    sessionStorage.clear();
  });

  function fill(newPassword: string, confirmPassword: string): void {
    const newInput = dom.querySelector<HTMLInputElement>('#inputNewPassword')!;
    const confirmInput = dom.querySelector<HTMLInputElement>('#inputConfirmPassword')!;

    newInput.value = newPassword;
    newInput.dispatchEvent(new Event('input'));
    confirmInput.value = confirmPassword;
    confirmInput.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  function submit(): void {
    dom.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    fixture.detectChanges();
  }

  describe('with a password-change session', () => {
    beforeEach(async () => {
      givenAPasswordChangeSession();
      await render();
    });

    it('posts the new password with the scoped token', () => {
      fill('a-much-longer-password', 'a-much-longer-password');
      submit();

      const request = http.expectOne(INTERNAL_AUTH.password);
      expect(request.request.body).toEqual({ newPassword: 'a-much-longer-password' });
      expect(request.request.headers.get('Authorization')).toBe(`Bearer ${CHANGE_TOKEN}`);

      request.flush(null, { status: 204, statusText: 'No Content' });
    });

    /**
     * BACK TO /login, NOT INTO THE DASHBOARD. The endpoint answers 204 with no
     * body, so there is no new token, and the change-password token never
     * carried the roles and perms the shell needs. A fresh login is the only
     * way to pick them up.
     */
    it('sends the user back to sign in properly', () => {
      fill('a-much-longer-password', 'a-much-longer-password');
      submit();

      http.expectOne(INTERNAL_AUTH.password).flush(null, { status: 204, statusText: 'No Content' });
      fixture.detectChanges();

      expect(navigate).toHaveBeenCalledWith(['/login'], { queryParams: { changed: 'true' } });
      expect(navigate).not.toHaveBeenCalledWith(['/']);
      expect(TestBed.inject(SessionStore).read()).toBeNull();
    });

    it('shows the five-minute limit, because that is the whole budget', () => {
      expect(dom.textContent).toContain('five minutes');
    });

    it('surfaces a refusal and keeps the session for another attempt', () => {
      fill('a-much-longer-password', 'a-much-longer-password');
      submit();

      http.expectOne(INTERNAL_AUTH.password).flush(
        { code: 'VALIDATION_FAILED', message: 'New password is required' },
        { status: 400, statusText: 'Bad Request' },
      );
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent?.trim()).toBe(
        'New password is required',
      );
      expect(TestBed.inject(SessionStore).read()?.accessToken).toBe(CHANGE_TOKEN);
      expect(navigate).not.toHaveBeenCalled();
    });

    describe('validation', () => {
      /**
       * Twelve characters, matching BootstrapAdminRunner's own floor — it
       * throws IllegalStateException below that. Checking here refuses a short
       * password before a round trip, not instead of one.
       */
      it('refuses a password shorter than twelve characters without a request', () => {
        fill('short', 'short');
        submit();

        // http.verify() in afterEach confirms nothing was sent.
        expect(dom.textContent).toContain('at least 12 characters');
        expect(navigate).not.toHaveBeenCalled();
      });

      /**
       * A FORM-LEVEL validator, which is the only way to see both controls.
       * A field-level version would have no access to its sibling and would
       * pass whatever it was given.
       */
      it('refuses a mismatched confirmation', () => {
        fill('a-much-longer-password', 'a-different-password');
        submit();

        expect(dom.textContent).toContain('The two passwords do not match.');
        expect(navigate).not.toHaveBeenCalled();
      });

      it('accepts a matching pair of sufficient length', () => {
        fill('a-much-longer-password', 'a-much-longer-password');
        submit();

        http.expectOne(INTERNAL_AUTH.password).flush(null, { status: 204, statusText: 'No Content' });
        expect(dom.textContent).not.toContain('do not match');
      });
    });
  });

  describe('reached directly, with no password change in progress', () => {
    beforeEach(async () => {
      await render();
    });

    /**
     * Saying so beats showing a form whose submit cannot succeed. The token
     * this page needs does not exist, so every attempt would fail on an
     * expired or absent session and read as the password being rejected.
     */
    it('says there is nothing to change rather than showing a dead form', () => {
      expect(dom.querySelector('.alert-warning')?.textContent).toContain(
        'no password change in progress',
      );
      expect(dom.querySelector('form')).toBeNull();
      expect(dom.querySelector('a[href="/login"]')).toBeTruthy();
    });
  });

  /**
   * An ordinary signed-in session is not a password-change session. Reaching
   * this page with one must not offer the form either.
   */
  describe('reached with an ordinary session', () => {
    beforeEach(async () => {
      sessionStorage.setItem(
        'ministore.dashboard.session',
        JSON.stringify({
          accessToken: CHANGE_TOKEN,
          refreshToken: 'refresh-abc',
          expiresAt: Date.now() + 900_000,
          mustChangePassword: false,
        }),
      );
      await render();
    });

    it('shows no form', () => {
      expect(dom.querySelector('form')).toBeNull();
      expect(dom.querySelector('.alert-warning')).toBeTruthy();
    });
  });
});
