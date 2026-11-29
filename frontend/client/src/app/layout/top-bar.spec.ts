import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router, provideRouter } from '@angular/router';
import { TopBar } from './top-bar';
import { SessionStore } from '../core/session.store';
import { CUSTOMER_AUTH } from '../core/api.config';
import { routes } from '../app.routes';

/**
 * The account entry — TASK-123 adding to TASK-120's contact strip.
 *
 * The template has no account menu anywhere, so this task had to put sign in,
 * register and sign out somewhere clickable. The right-hand column was already
 * `text-lg-right` and already the conventional position, so the entry JOINS
 * the template's delivery message rather than evicting it — which the first
 * test here is about.
 */
describe('TopBar', () => {
  let session: SessionStore;
  let http: HttpTestingController;

  beforeEach(async () => {
    localStorage.clear();
    await TestBed.configureTestingModule({
      imports: [TopBar],
      providers: [provideRouter(routes), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();

    session = TestBed.inject(SessionStore);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    localStorage.clear();
  });

  function render() {
    const fixture = TestBed.createComponent(TopBar);
    fixture.detectChanges();
    return { fixture, dom: fixture.nativeElement as HTMLElement };
  }

  /**
   * ADDITIVE, NOT A REPLACEMENT. The template shipped this message
   * deliberately and nothing in this task's description asks for it to go.
   */
  it('keeps the template’s delivery message', () => {
    const { dom } = render();

    expect(dom.textContent).toContain('3-5 Business days delivery');
  });

  /** TASK-120's placeholders are untouched: an obviously fake contact beats a plausible wrong one. */
  it('keeps the template’s placeholder contact details', () => {
    const { dom } = render();

    expect(dom.textContent).toContain('+ 1235 2355 98');
    expect(dom.textContent).toContain('youremail@email.com');
  });

  describe('signed out', () => {
    it('offers sign in and register', () => {
      const { dom } = render();

      const hrefs = Array.from(dom.querySelectorAll<HTMLAnchorElement>('a[href^="/"]')).map((a) =>
        a.getAttribute('href'),
      );
      expect(hrefs).toEqual(['/login', '/register']);
      expect(dom.querySelector('button')).toBeNull();
    });

    it('does not offer an account link', () => {
      const { dom } = render();

      expect(dom.textContent).not.toContain('My account');
      expect(dom.textContent).not.toContain('Sign out');
    });
  });

  describe('signed in', () => {
    beforeEach(() => session.setAccessToken('a-live-token', 900));

    it('offers the account page and a sign-out control', () => {
      const { dom } = render();

      expect(dom.querySelector<HTMLAnchorElement>('a[href="/account"]')).toBeTruthy();
      expect(dom.textContent).toContain('Sign out');
      expect(dom.textContent).not.toContain('Register');
    });

    /**
     * A BUTTON, NOT A LINK, and not for appearance. Sign out performs an
     * action and changes state; an anchor promises navigation, is followed by
     * crawlers and prefetchers, and can be middle-clicked into a new tab where
     * it would silently end the session in the original.
     */
    it('makes sign out a button rather than an anchor', () => {
      const { dom } = render();

      const button = dom.querySelector<HTMLButtonElement>('button');
      expect(button?.textContent?.trim()).toBe('Sign out');
      expect(button?.type).toBe('button');
      expect(dom.querySelector('a[href="#"]')).toBeNull();
    });

    it('revokes the token and returns to the home page', () => {
      const { fixture, dom } = render();
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl');
      session.rememberSession();

      dom.querySelector<HTMLButtonElement>('button')!.click();

      const request = http.expectOne(CUSTOMER_AUTH.logout);
      /*
       * AN EMPTY BODY, AND THE COOKIE DOES THE WORK — TASK-209. The token used
       * to travel in this body; it is now HttpOnly, so the browser attaches it
       * and `withCredentials` is what asks the browser to.
       */
      expect(request.request.body).toEqual({});
      expect(request.request.withCredentials).toBe(true);
      request.flush(null);
      fixture.detectChanges();

      expect(session.isSignedIn()).toBe(false);
      /*
       * HOME RATHER THAN /login. The shopper is leaving, not arriving, and the
       * storefront's signed-out state is a working shop. It also matters that
       * they may be ON a guarded page: staying put would leave customerGuard
       * to bounce them to /login with a returnUrl pointing back at the page
       * they just signed out of.
       */
      expect(navigate).toHaveBeenCalledWith('/');
    });

    /**
     * AuthService.logout() clears locally whether or not the revocation
     * succeeds — the shopper pressed sign out, so leaving them signed in
     * because the network failed is the wrong failure direction.
     */
    it('signs out locally even when the revocation fails', () => {
      const { fixture, dom } = render();
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl');
      session.rememberSession();

      dom.querySelector<HTMLButtonElement>('button')!.click();
      http.expectOne(CUSTOMER_AUTH.logout).error(new ProgressEvent('network error'));
      fixture.detectChanges();

      expect(session.isSignedIn()).toBe(false);
      expect(navigate).toHaveBeenCalledWith('/');
    });

    /** The entries swap without this component being told anything happened. */
    it('swaps back to signed-out entries when the session clears', () => {
      const { fixture, dom } = render();
      expect(dom.textContent).toContain('Sign out');

      session.clear();
      fixture.detectChanges();

      expect(dom.textContent).toContain('Sign in');
      expect(dom.textContent).not.toContain('Sign out');
    });
  });
});
