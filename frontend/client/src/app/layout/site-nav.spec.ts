import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { SiteNav } from './site-nav';
import { routes } from '../app.routes';
import { SessionStore } from '../core/session.store';
import { CartService } from '../core/cart.service';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';

/**
 * The navigation's behaviour — TASK-120's two Q-010 rewrites, plus what
 * TASK-121's routing added and broke.
 *
 * provideRouter(routes) IS NOT SCAFFOLDING HERE. It supplies the real route
 * table, so a routerLink pointing at a path this application does not serve
 * shows up as a wildcard match rather than as a link that looks fine.
 */
describe('SiteNav', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [SiteNav],
      providers: [provideRouter(routes), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
  });

  function render() {
    const fixture = TestBed.createComponent(SiteNav);
    fixture.detectChanges();
    return { fixture, dom: fixture.nativeElement as HTMLElement };
  }

  /** The <li> wrapping a given destination — routerLinkActive sits on the li. */
  function itemFor(dom: HTMLElement, href: string): HTMLElement {
    const link = dom.querySelector<HTMLAnchorElement>(`a.nav-link[href="${href}"]`);
    expect(link, `no nav link points at ${href}`).toBeTruthy();
    return link!.closest('li.nav-item')!;
  }

  function shopItem(dom: HTMLElement): HTMLElement {
    return dom.querySelector<HTMLElement>('li.nav-item.dropdown')!;
  }

  describe('the mobile menu', () => {
    /** Replaces Bootstrap's collapse plugin. */
    it('opens and closes on the toggler', () => {
      const { fixture, dom } = render();
      const collapse = dom.querySelector('#ftco-nav')!;
      const toggler = dom.querySelector<HTMLButtonElement>('.navbar-toggler')!;

      expect(collapse.classList.contains('show')).toBe(false);

      toggler.click();
      fixture.detectChanges();
      expect(collapse.classList.contains('show')).toBe(true);

      toggler.click();
      fixture.detectChanges();
      expect(collapse.classList.contains('show')).toBe(false);
    });

    /**
     * `show` is BOOTSTRAP 4's OWN CLASS on a `.collapse`, applied here by
     * Angular. Using a custom class instead would need custom CSS, which is
     * the opposite of why Q-010 kept the stylesheet.
     */
    it('uses Bootstrap’s own collapse classes', () => {
      const { dom } = render();
      const collapse = dom.querySelector('#ftco-nav')!;

      expect(collapse.classList.contains('collapse')).toBe(true);
      expect(collapse.classList.contains('navbar-collapse')).toBe(true);
    });

    /**
     * A collapse is opened and closed deliberately. Dismissing it on any stray
     * tap would fight the user on the small screen it exists for — so unlike
     * the dropdown, an outside click must NOT close it.
     */
    it('stays open when something outside it is clicked', () => {
      const { fixture, dom } = render();

      dom.querySelector<HTMLButtonElement>('.navbar-toggler')!.click();
      fixture.detectChanges();

      document.body.click();
      fixture.detectChanges();

      expect(dom.querySelector('#ftco-nav')!.classList.contains('show')).toBe(true);
    });

    it('reports its state to assistive technology', () => {
      const { fixture, dom } = render();
      const toggler = dom.querySelector<HTMLButtonElement>('.navbar-toggler')!;

      expect(toggler.getAttribute('aria-expanded')).toBe('false');

      toggler.click();
      fixture.detectChanges();
      expect(toggler.getAttribute('aria-expanded')).toBe('true');
    });
  });

  describe('the Shop dropdown', () => {
    /**
     * Replaces Bootstrap's dropdown plugin.
     *
     * CHANGED IN TASK-121: the menu is now always in the DOM and merely
     * hidden, where TASK-120 had it behind an @if. That is Bootstrap's own
     * model — `.dropdown-menu` is display:none, `.dropdown-menu.show` is
     * display:block — and it is required for the active state, because
     * RouterLinkActive decides by inspecting the RouterLinks beneath it and
     * cannot see links that do not exist while the menu is closed.
     */
    it('toggles `show` on a menu that is always present', () => {
      const { fixture, dom } = render();
      const trigger = dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!;
      const menu = dom.querySelector('.dropdown-menu')!;

      expect(menu).toBeTruthy();
      expect(menu.classList.contains('show')).toBe(false);

      trigger.click();
      fixture.detectChanges();
      expect(menu.classList.contains('show')).toBe(true);

      trigger.click();
      fixture.detectChanges();
      expect(menu.classList.contains('show')).toBe(false);
    });

    /**
     * Bootstrap's plugin closed on an outside click for free. Without it the
     * menu lingers, which reads as a bug the first time a user clicks
     * elsewhere.
     */
    it('closes when something outside it is clicked', () => {
      const { fixture, dom } = render();

      dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
      fixture.detectChanges();
      expect(dom.querySelector('.dropdown-menu')!.classList.contains('show')).toBe(true);

      document.body.click();
      fixture.detectChanges();

      expect(dom.querySelector('.dropdown-menu')!.classList.contains('show')).toBe(false);
    });

    /** The trigger is an href="#"; without preventDefault it would navigate. */
    it('does not navigate when the trigger is clicked', () => {
      const { dom } = render();
      const trigger = dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!;

      const event = new MouseEvent('click', { bubbles: true, cancelable: true });
      trigger.dispatchEvent(event);

      expect(event.defaultPrevented).toBe(true);
    });

    it('lists the five shop destinations', () => {
      const { dom } = render();

      const items = Array.from(dom.querySelectorAll('.dropdown-item')).map((a) =>
        a.textContent?.trim(),
      );
      expect(items).toEqual(['Shop', 'Wishlist', 'Single Product', 'Cart', 'Checkout']);
    });

    /**
     * FOUR OF THE FIVE ARE ROUTED AND ONE CANNOT BE. /product/:slug needs a
     * slug the navigation has no way to supply — a product is reached from a
     * listing, not from a menu — so "Single Product" stays a plain href rather
     * than linking to an invented slug that would 404. TASK-125 owns product
     * detail and can decide whether the item stays at all.
     */
    it('routes four of them and leaves Single Product unrouted', () => {
      const { dom } = render();
      const hrefs = Array.from(dom.querySelectorAll<HTMLAnchorElement>('.dropdown-item')).map((a) =>
        a.getAttribute('href'),
      );

      expect(hrefs).toEqual(['/shop', '/wishlist', '#', '/cart', '/checkout']);
    });
  });

  /**
   * THAT ROUTERLINK IS ACTUALLY APPLIED — TASK-121, and the reason this is a
   * test rather than an assumption.
   *
   * A routerLink in a standalone component whose `imports` omit RouterLink
   * compiles clean, renders, and silently does nothing: the attribute is
   * treated as a plain unknown attribute and no href is generated. TASK-137
   * was caught by exactly that (v11.15). An anchor with a resolved href is the
   * evidence that the directive ran.
   */
  describe('routing', () => {
    it('resolves an href for every routed link', () => {
      const { dom } = render();

      expect(dom.querySelector('a.navbar-brand')!.getAttribute('href')).toBe('/');
      expect(itemFor(dom, '/').textContent).toContain('Home');
      expect(itemFor(dom, '/about').textContent).toContain('About');
      expect(itemFor(dom, '/contact').textContent).toContain('Contact');
      expect(dom.querySelector('.cta a')!.getAttribute('href')).toBe('/cart');
    });

    /**
     * Every destination this component offers must be served by the real route
     * table. A routerLink at an unserved path navigates, matches the wildcard,
     * and lands the user on a 404 that looks intentional.
     */
    it('points only at paths the router actually serves', async () => {
      const { dom } = render();
      const router = TestBed.inject(Router);

      const internal = Array.from(dom.querySelectorAll<HTMLAnchorElement>('a[href^="/"]')).map(
        (a) => a.getAttribute('href')!,
      );
      expect(internal.length).toBeGreaterThan(5);

      for (const href of internal) {
        await router.navigateByUrl(href);
        const matched = router.routerState.snapshot.root.firstChild?.routeConfig?.path;

        expect(matched, `${href} fell through to the 404`).not.toBe('**');
      }
    });

    /**
     * exact: true IS REQUIRED. RouterLinkActive's default is a subset match and
     * '/' is contained in every URL, so without it Home stays highlighted
     * everywhere — wrong rather than missing, which is harder to notice.
     */
    it('marks Home active on the home route only', async () => {
      const { fixture, dom } = render();
      const router = TestBed.inject(Router);

      await router.navigateByUrl('/');
      fixture.detectChanges();
      expect(itemFor(dom, '/').classList.contains('active')).toBe(true);

      await router.navigateByUrl('/shop');
      fixture.detectChanges();
      expect(itemFor(dom, '/').classList.contains('active')).toBe(false);
    });

    /**
     * The template hard-codes `active` on the Shop dropdown for all five of
     * its shop-family pages. Four are dropdown destinations and are marked
     * here; /product/:slug is not, because nothing in the navigation links to
     * a specific product.
     *
     * A SESSION IS REQUIRED NOW, AND TASK-123 IS WHY. Two of the four
     * destinations — /wishlist and /checkout — moved inside that task's
     * guarded group, so navigating anonymously no longer lands on them at all:
     * customerGuard redirects to /login and the dropdown is correctly not
     * active for a page the shopper never reached. This test failed when the
     * guard arrived and the failure was right. What it is about is nav
     * highlighting, so it signs in and leaves the guarding to
     * app.routes.spec.ts.
     */
    it('marks the Shop dropdown active on its own destinations', async () => {
      const { fixture, dom } = render();
      const router = TestBed.inject(Router);
      TestBed.inject(SessionStore).setAccessToken('a-live-token', 900);

      for (const url of ['/shop', '/wishlist', '/cart', '/checkout']) {
        await router.navigateByUrl(url);
        fixture.detectChanges();

        expect(shopItem(dom).classList.contains('active'), `Shop not active on ${url}`).toBe(true);
      }

      await router.navigateByUrl('/about');
      fixture.detectChanges();
      expect(shopItem(dom).classList.contains('active')).toBe(false);
    });

    /**
     * THE DEFECT ROUTING INTRODUCED. The template reloaded the document on
     * every click, which reset the collapse for free. A SPA resets nothing, so
     * without this the open mobile menu sits on top of the page the user just
     * navigated to.
     */
    it('closes the mobile menu on navigation', async () => {
      const { fixture, dom } = render();
      const router = TestBed.inject(Router);

      dom.querySelector<HTMLButtonElement>('.navbar-toggler')!.click();
      fixture.detectChanges();
      expect(dom.querySelector('#ftco-nav')!.classList.contains('show')).toBe(true);

      await router.navigateByUrl('/shop');
      fixture.detectChanges();

      expect(dom.querySelector('#ftco-nav')!.classList.contains('show')).toBe(false);
    });

    /**
     * Closing on NavigationEnd rather than on each link's click is what makes
     * this pass: the router's own navigation fires no click anywhere, and
     * neither does the browser's back button.
     */
    it('closes the Shop dropdown on navigation', async () => {
      const { fixture, dom } = render();
      const router = TestBed.inject(Router);

      dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
      fixture.detectChanges();
      expect(dom.querySelector('.dropdown-menu')!.classList.contains('show')).toBe(true);

      await router.navigateByUrl('/cart');
      fixture.detectChanges();

      expect(dom.querySelector('.dropdown-menu')!.classList.contains('show')).toBe(false);
    });
  });

  /**
   * THE CART BADGE — TASK-126 replacing the template's hard-coded [0], and
   * this test exists because a break probe found it uncovered: putting the
   * literal back failed nothing at all.
   *
   * It reads a signal off the shared service, so an add from the product page
   * moves it with no event and no subscription here.
   */
  describe('the cart badge', () => {
    it('shows zero when the cart is empty or not yet known', () => {
      const { dom } = render();

      expect(dom.querySelector('.cta a')?.textContent).toContain('[0]');
    });

    it('shows the live count from the shared cart state', () => {
      const cart = TestBed.inject(CartService);
      const { fixture, dom } = render();

      cart.add('01a18856-eeee-789a-893b-9aab3983ee27', 4).subscribe();
      TestBed.inject(HttpTestingController)
        .expectOne((r) => r.url.endsWith('/api/v1/cart/items'))
        .flush({
          lines: [], unknownVariantIds: [], currency: 'VND',
          lineCount: 1, totalQuantity: 4, total: '502.0000', availabilityKnown: true,
        });
      fixture.detectChanges();

      expect(dom.querySelector('.cta a')?.textContent).toContain('[4]');
    });
  });

  /**
   * THE REMAP v11.28 RECORDED. open-iconic was dropped — 152 kB of CSS and
   * font for this one glyph — so `oi-menu` became `ion-ios-menu`. `oi-menu`
   * must be absent, not merely unused: a stale reference renders as a blank
   * box with nothing logged.
   */
  it('uses the remapped menu glyph and no open-iconic reference', () => {
    const { dom } = render();

    expect(dom.querySelector('.ion-ios-menu')).toBeTruthy();
    expect(dom.innerHTML).not.toContain('oi-menu');
  });

  /**
   * Blog is absent, and deliberately: TASK-117 dropped blog.html and
   * blog-single.html because there is no blog service and no posts table, so
   * the link would advertise a feature that does not exist (v11.26).
   */
  it('offers no blog link', () => {
    const { dom } = render();

    const labels = Array.from(dom.querySelectorAll('.nav-link')).map((a) => a.textContent?.trim());
    expect(labels).not.toContain('Blog');
    expect(labels).toContain('About');
    expect(labels).toContain('Contact');
  });

  /** Q-010: nothing here may depend on Bootstrap's JavaScript. */
  it('carries no Bootstrap JavaScript hooks', () => {
    const { dom } = render();

    expect(dom.querySelectorAll('[data-toggle]').length).toBe(0);
    expect(dom.querySelectorAll('[data-target]').length).toBe(0);
  });

  /**
   * No template page filenames survive. A leftover `href="shop.html"` would
   * trigger a FULL PAGE RELOAD onto a file the build does not emit — the exact
   * opposite of this task's expected result, and it would look like a broken
   * server rather than a broken link.
   */
  it('links to no template page filenames', () => {
    const { dom } = render();

    expect(dom.innerHTML).not.toContain('.html');
  });
});
