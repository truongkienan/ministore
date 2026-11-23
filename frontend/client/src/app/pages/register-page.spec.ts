import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from '../app.config';
import { CUSTOMER_AUTH } from '../core/api.config';
import { SessionStore } from '../core/session.store';
import { RECOMMENDED_MIN_LENGTH } from '../core/password-policy';

const CREATED = { customerId: '01a20367-ab32-7904-9957-e4cb238398ea', email: 'new@example.com' };
const TOKENS = {
  accessToken: 'access-1',
  refreshToken: 'refresh-1',
  tokenType: 'Bearer',
  expiresIn: 900,
};

/**
 * Create an account — TASK-123.
 *
 * EVERY SERVER RESPONSE HERE WAS PROBED LIVE against the running stack, and
 * the bodies are copied from the real ones. Three distinct failure shapes come
 * back from this one endpoint, and only one of them announces itself as a
 * field problem.
 */
describe('RegisterPage', () => {
  let http: HttpTestingController;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    /*
     * A SUCCESSFUL SIGN-IN NOW TRIGGERS A CART CALL — TASK-126 folds the guest
     * cart in at this moment, and with no guest token stored that becomes a
     * plain GET /cart to populate the badge. Draining it here rather than in
     * each test: it is a side effect of signing in, not the subject of any
     * assertion in this file, and `mergeAfterSignIn` has its own tests.
     */
    for (const request of http.match((r) => r.url.endsWith('/api/v1/cart'))) {
      request.flush({
        lines: [], unknownVariantIds: [], currency: null,
        lineCount: 0, totalQuantity: 0, total: '0.0000', availabilityKnown: true,
      });
    }
    http.verify();
    localStorage.clear();
  });

  async function open(url = '/register') {
    const harness = await RouterTestingHarness.create(url);
    return { harness, dom: harness.routeNativeElement as HTMLElement };
  }

  function fill(dom: HTMLElement, name: string, email: string, password: string) {
    const set = (selector: string, value: string) => {
      const input = dom.querySelector<HTMLInputElement>(selector)!;
      input.value = value;
      input.dispatchEvent(new Event('input'));
    };
    set('#register-name', name);
    set('#register-email', email);
    set('#register-password', password);
  }

  function submit(dom: HTMLElement) {
    dom.querySelector('form')!.dispatchEvent(new Event('submit'));
  }

  it('renders three labelled fields', async () => {
    const { dom } = await open();

    expect(dom.querySelector('label[for="register-name"]')?.textContent?.trim()).toBe('Full name');
    expect(dom.querySelector('label[for="register-email"]')?.textContent?.trim()).toBe('Email');
    expect(dom.querySelector('label[for="register-password"]')?.textContent?.trim()).toBe(
      'Password',
    );
    expect(dom.querySelector('#register-password')?.getAttribute('autocomplete')).toBe(
      'new-password',
    );
  });

  /**
   * THE HINT AND THE VALIDATOR READ THE SAME CONSTANT, so the number a shopper
   * is told is necessarily the number enforced. It is NOT this machine's
   * server minimum: infra/.env sets CUSTOMER_PASSWORD_MIN_LENGTH=3 and the
   * server's refusal says "at least 3 characters" (probed). Stricter than the
   * dev server is the safe direction — see password-policy.ts.
   */
  it('asks for the recommended minimum and says so', async () => {
    const { dom } = await open();

    expect(dom.querySelector('#register-password-hint')?.textContent).toContain(
      `At least ${RECOMMENDED_MIN_LENGTH} characters`,
    );
  });

  it('refuses a short password locally, without a round trip', async () => {
    const { harness, dom } = await open();

    fill(dom, 'New Shopper', 'new@example.com', 'short');
    submit(dom);
    harness.detectChanges();

    expect(dom.textContent).toContain(
      `Password must be at least ${RECOMMENDED_MIN_LENGTH} characters.`,
    );
    http.expectNone(CUSTOMER_AUTH.register);
  });

  it('shows all three messages when submitted empty', async () => {
    const { harness, dom } = await open();

    submit(dom);
    harness.detectChanges();

    const messages = Array.from(dom.querySelectorAll('.invalid-feedback')).map((e) =>
      e.textContent?.trim(),
    );
    expect(messages).toEqual([
      'Full name is required.',
      'Email is required.',
      'Password is required.',
    ]);
    http.expectNone(CUSTOMER_AUTH.register);
  });

  describe('the three server failure shapes', () => {
    /**
     * PROBED: 400 VALIDATION_FAILED, WITH fieldErrors keyed by field name —
     * the only one of the three that announces itself. Two at once, to prove
     * each lands on its own control rather than the first winning.
     */
    it('puts bean-validation errors on their own controls', async () => {
      const { harness, dom } = await open();

      fill(dom, 'New Shopper', 'taken@example.com', 'a-long-enough-password');
      submit(dom);
      harness.detectChanges();

      http.expectOne(CUSTOMER_AUTH.register).flush(
        {
          status: 400,
          code: 'VALIDATION_FAILED',
          message: 'One or more fields are invalid.',
          fieldErrors: [
            { field: 'email', message: 'Email must be a valid address' },
            { field: 'fullName', message: 'Full name is required' },
          ],
        },
        { status: 400, statusText: 'Bad Request' },
      );
      harness.detectChanges();

      expect(dom.querySelector('#register-email-error')?.textContent?.trim()).toBe(
        'Email must be a valid address',
      );
      expect(dom.querySelector('#register-name-error')?.textContent?.trim()).toBe(
        'Full name is required',
      );
      expect(dom.querySelector('.alert-danger')).toBeNull();
    });

    /**
     * PROBED: 409 EMAIL_ALREADY_EXISTS with NO fieldErrors key at all —
     * DuplicateEmailException extends ConflictException and never goes through
     * bean validation. It belongs on the email control nonetheless: a shopper
     * told this in a page-level banner has to work out for themselves which of
     * three boxes to change.
     */
    it('routes a duplicate email onto the email control', async () => {
      const { harness, dom } = await open();

      fill(dom, 'New Shopper', 'taken@example.com', 'a-long-enough-password');
      submit(dom);
      harness.detectChanges();

      http.expectOne(CUSTOMER_AUTH.register).flush(
        {
          status: 409,
          code: 'EMAIL_ALREADY_EXISTS',
          message: 'An account with that email address already exists.',
          path: '/api/v1/auth/customers/register',
        },
        { status: 409, statusText: 'Conflict' },
      );
      harness.detectChanges();

      expect(dom.querySelector('#register-email-error')?.textContent?.trim()).toBe(
        'An account with that email address already exists.',
      );
      expect(dom.querySelector('.alert-danger')).toBeNull();
    });

    /**
     * PROBED: 400 PASSWORD_TOO_SHORT, also with no fieldErrors — a
     * BusinessException. THE SERVER'S WORDING WINS over the form's hint,
     * because it carries the actual minimum and the client does not know it:
     * on this machine the message reads "at least 3 characters" while the form
     * asks for 12.
     */
    it('routes the server’s password rule onto the password control', async () => {
      const { harness, dom } = await open();

      fill(dom, 'New Shopper', 'new@example.com', 'a-long-enough-password');
      submit(dom);
      harness.detectChanges();

      http.expectOne(CUSTOMER_AUTH.register).flush(
        {
          status: 400,
          code: 'PASSWORD_TOO_SHORT',
          message: 'Password must be at least 16 characters.',
          path: '/api/v1/auth/customers/register',
        },
        { status: 400, statusText: 'Bad Request' },
      );
      harness.detectChanges();

      expect(dom.textContent).toContain('Password must be at least 16 characters.');
      expect(dom.querySelector('.alert-danger')).toBeNull();
    });

    /** Anything unrecognised stays a banner rather than being attributed to a guessed field. */
    it('leaves an unrecognised failure in the banner', async () => {
      const { harness, dom } = await open();

      fill(dom, 'New Shopper', 'new@example.com', 'a-long-enough-password');
      submit(dom);
      harness.detectChanges();

      http
        .expectOne(CUSTOMER_AUTH.register)
        .flush(null, { status: 500, statusText: 'Server Error' });
      harness.detectChanges();

      expect(dom.querySelector('.alert-danger')).toBeTruthy();
      expect(dom.querySelector('#register-email-error')).toBeNull();
    });
  });

  describe('registering then signing in', () => {
    /**
     * REGISTER DOES NOT SIGN ANYONE IN. Probed: 201 with {customerId, email}
     * and no tokens at all, so two calls are required and the order matters.
     */
    it('signs the new shopper in and lands on the returnUrl', async () => {
      const { harness, dom } = await open('/register?returnUrl=%2Fcheckout');
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl');

      fill(dom, 'New Shopper', 'new@example.com', 'a-long-enough-password');
      submit(dom);
      harness.detectChanges();

      const created = http.expectOne(CUSTOMER_AUTH.register);
      expect(created.request.body).toEqual({
        email: 'new@example.com',
        password: 'a-long-enough-password',
        fullName: 'New Shopper',
      });
      created.flush(CREATED, { status: 201, statusText: 'Created' });

      http.expectOne(CUSTOMER_AUTH.login).flush(TOKENS);
      harness.detectChanges();

      expect(TestBed.inject(SessionStore).isSignedIn()).toBe(true);
      expect(navigate).toHaveBeenCalledWith('/checkout');
    });

    /**
     * THE TWO FAILURES ARE NOT THE SAME, AND THIS IS THE TEST FOR IT. The
     * account EXISTS by the time the login runs, so reporting "registration
     * failed" would be a lie that sends the shopper round to try again and hit
     * EMAIL_ALREADY_EXISTS on an account they already own. A single catchError
     * across both calls cannot tell the two apart.
     */
    it('says the account was created when only the sign-in failed', async () => {
      const { harness, dom } = await open();

      fill(dom, 'New Shopper', 'new@example.com', 'a-long-enough-password');
      submit(dom);
      harness.detectChanges();

      http.expectOne(CUSTOMER_AUTH.register).flush(CREATED, { status: 201, statusText: 'Created' });
      http.expectOne(CUSTOMER_AUTH.login).error(new ProgressEvent('network error'));
      harness.detectChanges();

      const notice = dom.querySelector('.alert-success');
      expect(notice?.textContent).toContain('Your account was created');
      expect(notice?.textContent).toContain('Please sign in');
      /*
       * A SUCCESS STYLE, NOT A DANGER ONE. Nothing the shopper did went wrong,
       * and alert-danger here would send them off to register a second time.
       */
      expect(dom.querySelector('.alert-danger')).toBeNull();
      expect(notice?.querySelector('a[href*="/login"]')).toBeTruthy();
    });

    /** No login attempt at all when the registration itself failed. */
    it('does not attempt a sign-in when registration failed', async () => {
      const { harness, dom } = await open();

      fill(dom, 'New Shopper', 'taken@example.com', 'a-long-enough-password');
      submit(dom);
      harness.detectChanges();

      http.expectOne(CUSTOMER_AUTH.register).flush(
        { status: 409, code: 'EMAIL_ALREADY_EXISTS', message: 'An account with that email address already exists.' },
        { status: 409, statusText: 'Conflict' },
      );
      harness.detectChanges();

      http.expectNone(CUSTOMER_AUTH.login);
      expect(dom.querySelector('.alert-success')).toBeNull();
    });

    it('re-enables the button after a failed registration', async () => {
      const { harness, dom } = await open();

      fill(dom, 'New Shopper', 'taken@example.com', 'a-long-enough-password');
      submit(dom);
      harness.detectChanges();

      http
        .expectOne(CUSTOMER_AUTH.register)
        .flush(null, { status: 409, statusText: 'Conflict' });
      harness.detectChanges();

      expect(dom.querySelector<HTMLButtonElement>('button[type="submit"]')!.disabled).toBe(false);
    });
  });
});
