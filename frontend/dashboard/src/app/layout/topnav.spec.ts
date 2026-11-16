import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { INTERNAL_AUTH } from '../core/api.config';
import { SessionStore } from '../core/session.store';
import { ADMIN_TOKEN } from '../core/test-tokens';
import { Topnav } from './topnav';

/**
 * The behaviours Q-009 moved from Bootstrap's JavaScript to Angular state —
 * TASK-137 — plus the sign-out TASK-138 wired into the menu it left inert.
 *
 * FORGETTING provideHttpClientTesting IN A NEW SPEC DOES NOT FAIL — it reaches
 * the network. Angular 22's TestBed resolves HttpClient against a REAL
 * FetchBackend when nothing provides one, so a component injecting AuthService
 * constructs and renders happily with only provideRouter, and any test that
 * triggers a request makes an actual call to localhost:8090.
 *
 * Measured rather than assumed, with a throwaway spec providing only
 * provideRouter: "AuthService OK | Topnav OK | logout() subscribed with NO
 * error". Nothing thrown at any step.
 *
 * REMOVING THE TWO PROVIDERS BELOW DOES fail this spec now — but on
 * `No provider found for HttpTestingController`, which is this file's own
 * scaffolding rather than evidence of the hazard. Worth distinguishing,
 * because the failure mode that matters is the silent one in a spec that never
 * asks for HttpTestingController at all. Runs, throws nothing, does the wrong
 * thing quietly — the same shape as the inert routerLink this component was
 * caught by in TASK-137.
 */
describe('Topnav', () => {
  let http: HttpTestingController;

  beforeEach(async () => {
    sessionStorage.clear();

    await TestBed.configureTestingModule({
      imports: [Topnav],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();

    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    sessionStorage.clear();
  });

  function render() {
    const fixture = TestBed.createComponent(Topnav);
    fixture.detectChanges();
    return { fixture, dom: fixture.nativeElement as HTMLElement };
  }

  /** The sidebar toggle, replacing jQuery's body.toggleClass. */
  it('emits toggleSidenav when the hamburger is pressed', () => {
    const { fixture, dom } = render();

    let emitted = 0;
    fixture.componentInstance.toggleSidenav.subscribe(() => emitted++);

    dom.querySelector<HTMLButtonElement>('#sidebarToggle')!.click();

    expect(emitted).toBe(1);
  });

  /** The user menu, replacing Bootstrap's dropdown plugin. */
  it('opens and closes the user menu on its trigger', () => {
    const { fixture, dom } = render();

    expect(dom.querySelector('.dropdown-menu')).toBeNull();

    dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
    fixture.detectChanges();
    expect(dom.querySelector('.dropdown-menu.show')).toBeTruthy();

    dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
    fixture.detectChanges();
    expect(dom.querySelector('.dropdown-menu')).toBeNull();
  });

  /**
   * Bootstrap's dropdown closed on an outside click for free. Without this the
   * menu lingers, which reads as a bug the first time a user clicks elsewhere.
   */
  it('closes the user menu when something outside it is clicked', () => {
    const { fixture, dom } = render();

    dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
    fixture.detectChanges();
    expect(dom.querySelector('.dropdown-menu.show')).toBeTruthy();

    document.body.click();
    fixture.detectChanges();

    expect(dom.querySelector('.dropdown-menu')).toBeNull();
  });

  /** Nothing here may depend on Bootstrap's JavaScript — Q-009. */
  it('uses no Bootstrap JavaScript behaviours', () => {
    const { dom } = render();

    expect(dom.querySelectorAll('[data-toggle]').length).toBe(0);
    expect(dom.querySelectorAll('[data-bs-toggle]').length).toBe(0);
  });

  /**
   * Sign-out — TASK-138, filling in the "TASK-138 wires sign-out" comment
   * TASK-137 left in this template.
   */
  describe('sign-out', () => {
    function signIn(): void {
      TestBed.inject(SessionStore).write({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'refresh-abc',
        expiresAt: Date.now() + 900_000,
        mustChangePassword: false,
      });
      TestBed.inject(AuthService).restore();
    }

    function openMenu() {
      const rendered = render();
      rendered.dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
      rendered.fixture.detectChanges();
      return rendered;
    }

    it('names the signed-in user in the menu', () => {
      signIn();
      const { dom } = openMenu();

      expect(dom.querySelector('.dropdown-header')?.textContent?.trim()).toBe('admin');
    });

    it('omits the header when nobody is signed in', () => {
      const { dom } = openMenu();

      expect(dom.querySelector('.dropdown-header')).toBeNull();
    });

    it('revokes the refresh token and navigates to the login page', async () => {
      signIn();
      const { dom } = openMenu();
      const router = TestBed.inject(Router);
      const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);

      const signOut = Array.from(dom.querySelectorAll<HTMLButtonElement>('.dropdown-item')).find(
        (item) => item.textContent?.trim() === 'Sign out',
      )!;
      signOut.click();

      http.expectOne(INTERNAL_AUTH.logout).flush(null, { status: 204, statusText: 'No Content' });

      expect(navigate).toHaveBeenCalledWith(['/login']);
      expect(TestBed.inject(SessionStore).read()).toBeNull();
    });

    /**
     * Sign out is a BUTTON, not an <a href="#">.
     *
     * TASK-137 shipped the template's placeholder anchors and was caught by a
     * routerLink that rendered a link doing nothing. An <a href="#"> that
     * depends on a click handler is the same trap: it looks interactive whether
     * or not anything is wired to it, and it navigates if the handler is gone.
     */
    it('uses a button rather than an inert anchor', () => {
      const { dom } = openMenu();

      const items = Array.from(dom.querySelectorAll('.dropdown-item'));
      expect(items.length).toBeGreaterThan(0);
      expect(items.some((item) => item.tagName === 'BUTTON')).toBe(true);
      expect(items.filter((item) => item.getAttribute('href') === '#')).toEqual([]);
    });
  });
});
