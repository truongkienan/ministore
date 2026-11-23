import { TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from '../app.config';
import { CUSTOMER_AUTH } from '../core/api.config';
import { SessionStore } from '../core/session.store';

const TOKENS = {
  accessToken: 'access-1',
  refreshToken: 'refresh-1',
  tokenType: 'Bearer',
  expiresIn: 900,
};

/**
 * Sign in — TASK-123.
 *
 * DRIVEN THROUGH RouterTestingHarness WITH A REAL URL, not by setting inputs
 * on a bare component. `returnUrl` and `expired` arrive as query-parameter
 * bindings, which work only because TASK-121 passed
 * withComponentInputBinding() to provideRouter — and taking appConfig's own
 * providers means removing that feature fails here rather than passing against
 * a reconstruction.
 */
describe('LoginPage', () => {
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
    /*
     * AND THE ADDRESS BOOK, because one test navigates to /checkout to prove
     * the returnUrl was honoured — and TASK-128 made that a real page which
     * loads the cart and the saved addresses on arrival. Draining the named
     * calls rather than everything: the subject of this file is the login
     * page, and whatever its destination fetches is incidental, but a blanket
     * drain would stop verify() catching a stray request that matters.
     */
    for (const request of http.match((r) => r.url.endsWith('/api/v1/customers/me/addresses'))) {
      request.flush([]);
    }
    /*
     * And the country list, which /checkout fetches when the shopper has no
     * saved address — the empty [] flushed just above is exactly that case.
     */
    for (const request of http.match((r) => r.url.endsWith('/api/v1/addresses/countries'))) {
      request.flush([]);
    }
    http.verify();
    localStorage.clear();
  });

  async function open(url = '/login') {
    const harness = await RouterTestingHarness.create(url);
    return { harness, dom: harness.routeNativeElement as HTMLElement };
  }

  function fill(dom: HTMLElement, email: string, password: string) {
    const set = (selector: string, value: string) => {
      const input = dom.querySelector<HTMLInputElement>(selector)!;
      input.value = value;
      input.dispatchEvent(new Event('input'));
    };
    set('#login-email', email);
    set('#login-password', password);
  }

  function submit(dom: HTMLElement) {
    dom.querySelector('form')!.dispatchEvent(new Event('submit'));
  }

  it('renders labelled fields rather than placeholders alone', async () => {
    const { dom } = await open();

    /*
     * The template disagrees with itself: contact.html uses placeholders for
     * all four fields and checkout.html uses fourteen real labels. A
     * placeholder vanishes the moment the shopper types, so a sign-in form
     * built the contact way is an accessibility failure.
     */
    expect(dom.querySelector('label[for="login-email"]')?.textContent?.trim()).toBe('Email');
    expect(dom.querySelector('label[for="login-password"]')?.textContent?.trim()).toBe('Password');
    expect(dom.querySelector('#login-email')?.getAttribute('autocomplete')).toBe('email');
    expect(dom.querySelector('#login-password')?.getAttribute('autocomplete')).toBe(
      'current-password',
    );
  });

  /**
   * markAllAsTouched is what makes these appear. Without it a shopper pressing
   * Sign in on an empty form gets nothing at all — the controls are invalid
   * but untouched, every message is suppressed, and the button looks broken.
   */
  it('shows both messages when submitted empty, and sends nothing', async () => {
    const { harness, dom } = await open();

    submit(dom);
    harness.detectChanges();

    const messages = Array.from(dom.querySelectorAll('.invalid-feedback')).map((e) =>
      e.textContent?.trim(),
    );
    expect(messages).toEqual(['Email is required.', 'Password is required.']);
    http.expectNone(CUSTOMER_AUTH.login);
  });

  it('rejects a malformed email before calling the server', async () => {
    const { harness, dom } = await open();

    fill(dom, 'not-an-email', 'whatever');
    submit(dom);
    harness.detectChanges();

    expect(dom.textContent).toContain('Enter a valid email address.');
    http.expectNone(CUSTOMER_AUTH.login);
  });

  /**
   * NO minLength ON SIGN-IN, deliberately, unlike the register form. An
   * existing customer whose password predates a policy change must still be
   * able to get in: a client-side minimum would refuse them without ever
   * asking the server that would have let them through.
   */
  it('accepts a short password at sign-in', async () => {
    const { harness, dom } = await open();

    fill(dom, 'shopper@example.com', 'xy');
    submit(dom);
    harness.detectChanges();

    http.expectOne(CUSTOMER_AUTH.login).flush(TOKENS);
    expect(TestBed.inject(SessionStore).isSignedIn()).toBe(true);
  });

  /** THE EXPECTED RESULT'S SECOND HALF: "returned after login". */
  it('returns the shopper to the returnUrl the guard supplied', async () => {
    const { harness, dom } = await open('/login?returnUrl=%2Fcheckout');
    const router = TestBed.inject(Router);

    fill(dom, 'shopper@example.com', 'a-real-password');
    submit(dom);
    harness.detectChanges();

    http.expectOne(CUSTOMER_AUTH.login).flush(TOKENS);
    await harness.navigateByUrl('/checkout');

    expect(router.url).toBe('/checkout');
  });

  it('defaults to the home page when no returnUrl was supplied', async () => {
    const { harness, dom } = await open('/login');
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl');

    fill(dom, 'shopper@example.com', 'a-real-password');
    submit(dom);
    harness.detectChanges();

    http.expectOne(CUSTOMER_AUTH.login).flush(TOKENS);

    expect(navigate).toHaveBeenCalledWith('/');
  });

  /**
   * The flag TASK-122's refresh interceptor sends when a refresh was refused.
   * A STATUS role, not an alert: nothing the shopper just did went wrong.
   */
  it('explains an expired session when sent here by the interceptor', async () => {
    const { dom } = await open('/login?expired=true');

    const notice = dom.querySelector('.alert-warning');
    expect(notice?.textContent).toContain('Your session has ended');
    expect(notice?.getAttribute('role')).toBe('status');
    expect(dom.querySelector('.alert-danger')).toBeNull();
  });

  it('shows no expiry notice on an ordinary visit', async () => {
    const { dom } = await open('/login');

    expect(dom.querySelector('.alert-warning')).toBeNull();
  });

  /**
   * PROBED: wrong credentials return 401 with the envelope and the code
   * INVALID_CREDENTIALS. It is not mapped to a field, because the page cannot
   * know which of the two was wrong — and must not guess.
   */
  it('shows the server’s sentence for wrong credentials', async () => {
    const { harness, dom } = await open();

    fill(dom, 'shopper@example.com', 'wrong-password');
    submit(dom);
    harness.detectChanges();

    http.expectOne(CUSTOMER_AUTH.login).flush(
      {
        status: 401,
        code: 'INVALID_CREDENTIALS',
        message: 'Email or password is incorrect.',
        path: '/api/v1/auth/customers/login',
      },
      { status: 401, statusText: 'Unauthorized' },
    );
    harness.detectChanges();

    const banner = dom.querySelector('.alert-danger');
    expect(banner?.textContent?.trim()).toBe('Email or password is incorrect.');
    expect(banner?.getAttribute('role')).toBe('alert');
  });

  /**
   * A LOCKED ACCOUNT IS INDISTINGUISHABLE FROM A WRONG PASSWORD, and this
   * records that rather than working around it. CustomerLoginService throws
   * InvalidCredentialsException for a locked account, an inactive account AND
   * a wrong password, all with the same sentence — deliberate
   * non-enumeration. docs/authentication.md documents a five-failure
   * fifteen-minute lockout, so the instinct to surface it is natural and
   * there is no signal to build it from. If this page ever claims an account
   * is locked, it is guessing.
   */
  it('says nothing about lockout, because the server gives no signal', async () => {
    const { harness, dom } = await open();

    fill(dom, 'locked@example.com', 'any-password');
    submit(dom);
    harness.detectChanges();

    http.expectOne(CUSTOMER_AUTH.login).flush(
      { status: 401, code: 'INVALID_CREDENTIALS', message: 'Email or password is incorrect.' },
      { status: 401, statusText: 'Unauthorized' },
    );
    harness.detectChanges();

    expect(dom.textContent?.toLowerCase()).not.toContain('locked');
    expect(dom.textContent?.toLowerCase()).not.toContain('too many');
  });

  /** The button must not stay disabled after a failure, or the form is dead. */
  it('re-enables the button after a failed attempt', async () => {
    const { harness, dom } = await open();

    fill(dom, 'shopper@example.com', 'wrong');
    submit(dom);
    harness.detectChanges();

    http.expectOne(CUSTOMER_AUTH.login).flush(null, { status: 401, statusText: 'Unauthorized' });
    harness.detectChanges();

    expect(dom.querySelector<HTMLButtonElement>('button[type="submit"]')!.disabled).toBe(false);
  });

  /**
   * THE GUEST CART IS FOLDED IN ON SIGN-IN — TASK-126, and this test exists
   * because a break probe found the behaviour entirely uncovered: removing the
   * call failed nothing, since the afterEach drains the request rather than
   * asserting it.
   *
   * Without it a shopper who filled a basket as a guest watches it empty the
   * moment they sign in.
   */
  it('merges the guest cart after a successful sign-in', async () => {
    localStorage.setItem('ministore.client.cart', 'a-guest-token-of-exactly-43-chars-long-xxxx');
    const { harness, dom } = await open();

    fill(dom, 'shopper@example.com', 'a-real-password');
    submit(dom);
    harness.detectChanges();

    http.expectOne(CUSTOMER_AUTH.login).flush(TOKENS);

    const merge = http.expectOne((r) => r.url.endsWith('/api/v1/cart/merge'));
    expect(merge.request.body).toEqual({
      guestToken: 'a-guest-token-of-exactly-43-chars-long-xxxx',
    });
    merge.flush({
      lines: [], unknownVariantIds: [], currency: null,
      lineCount: 0, totalQuantity: 0, total: '0.0000', availabilityKnown: true,
    });
  });

  /** With no guest cart there is nothing to merge, so it just reads. */
  it('reads the cart instead when there is no guest basket', async () => {
    const { harness, dom } = await open();

    fill(dom, 'shopper@example.com', 'a-real-password');
    submit(dom);
    harness.detectChanges();

    http.expectOne(CUSTOMER_AUTH.login).flush(TOKENS);

    http.expectNone((r) => r.url.endsWith('/api/v1/cart/merge'));
    /* The plain GET is drained by afterEach. */
  });

  /**
   * THE returnUrl IS CARRIED TO THE REGISTER LINK. A shopper sent here from
   * /checkout who registers instead should still land back at /checkout;
   * dropping it strands them on the home page having forgotten the errand.
   */
  it('passes the returnUrl on to the register link', async () => {
    const { dom } = await open('/login?returnUrl=%2Fcheckout');

    const link = dom.querySelector<HTMLAnchorElement>('a[href*="/register"]')!;
    expect(link.getAttribute('href')).toContain('returnUrl=%2Fcheckout');
  });
});
