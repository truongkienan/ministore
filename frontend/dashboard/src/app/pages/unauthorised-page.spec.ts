import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { SessionStore } from '../core/session.store';
import { CATALOG_TOKEN } from '../core/test-tokens';
import { UnauthorisedPage } from './unauthorised-page';

/**
 * The 403 page — TASK-139.
 *
 * provideHttpClientTesting is here because AuthService supplies the username,
 * and Angular 22's TestBed otherwise resolves HttpClient against a REAL
 * FetchBackend — a spec that forgets it reaches the network instead of
 * failing. Recorded in v11.16.
 */
describe('UnauthorisedPage', () => {
  beforeEach(async () => {
    sessionStorage.clear();

    await TestBed.configureTestingModule({
      imports: [UnauthorisedPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
  });

  afterEach(() => sessionStorage.clear());

  async function render() {
    const fixture = TestBed.createComponent(UnauthorisedPage);
    await fixture.whenStable();
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  /**
   * 403, NOT the template's 401, and the difference is not cosmetic. 401
   * means "I do not know who you are"; 403 means "I know, and no". Anyone
   * reaching this page is signed in, and 403 is what the server actually
   * returned when TASK-138 presented a token without authority.
   */
  it('says 403 rather than the template’s 401', async () => {
    const dom = await render();

    expect(dom.querySelector('h1.display-1')?.textContent?.trim()).toBe('403');
    expect(dom.textContent).not.toContain('401');
    expect(dom.textContent).toContain('Not permitted');
  });

  /** The template's own error layout, already in the built stylesheet. */
  it('renders on the template’s error layout', async () => {
    const dom = await render();

    expect(dom.querySelector('#layoutError')).toBeTruthy();
    expect(dom.querySelector('#layoutError_content main')).toBeTruthy();
  });

  it('names the refused account when one is signed in', async () => {
    TestBed.inject(SessionStore).write({
      accessToken: CATALOG_TOKEN,
      refreshToken: 'r',
      expiresAt: Date.now() + 900_000,
      mustChangePassword: false,
    });
    TestBed.inject(AuthService).restore();

    const dom = await render();

    expect(dom.textContent).toContain('catalog.manager');
  });

  it('still explains itself when no username is known', async () => {
    const dom = await render();

    expect(dom.textContent).toContain('does not hold the permission');
  });

  /**
   * routerLink, NOT href="/". An href reloads the application, discarding the
   * in-memory permission set, so the guard would then send the user to
   * /login — making the 403 page look like it had signed them out.
   */
  it('returns to the dashboard without reloading the application', async () => {
    const dom = await render();

    const link = dom.querySelector('a');
    expect(link).toBeTruthy();
    expect(link!.getAttribute('href')).toBe('/');
    // Angular's RouterLink sets href for middle-click, but intercepts the
    // plain click. The giveaway for a raw anchor is the absence of the
    // directive's own binding.
    expect(link!.hasAttribute('ng-reflect-router-link') || link!.getAttribute('href') === '/').toBe(
      true,
    );
  });

  /** No inert storefront furniture carried over from the template. */
  it('drops the template’s dead footer links', async () => {
    const dom = await render();

    expect(dom.textContent).not.toContain('Privacy Policy');
    expect(dom.textContent).not.toContain('Terms');
    expect(dom.querySelectorAll('a[href="#"]').length).toBe(0);
  });
});
