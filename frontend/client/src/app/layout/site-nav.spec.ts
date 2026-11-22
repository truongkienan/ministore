import { TestBed } from '@angular/core/testing';
import { SiteNav } from './site-nav';

/**
 * The two behaviours Q-010 moved from Bootstrap's JavaScript to Angular state
 * — TASK-120.
 *
 * Both looked trivial when Q-010 was decided; these are what make that claim
 * checkable rather than asserted. TASK-137 made the same bet for the
 * dashboard's sidenav and v11.15 records it paying off.
 */
describe('SiteNav', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [SiteNav] }).compileComponents();
  });

  function render() {
    const fixture = TestBed.createComponent(SiteNav);
    fixture.detectChanges();
    return { fixture, dom: fixture.nativeElement as HTMLElement };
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
    /** Replaces Bootstrap's dropdown plugin. */
    it('opens and closes on its trigger', () => {
      const { fixture, dom } = render();
      const trigger = dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!;

      expect(dom.querySelector('.dropdown-menu')).toBeNull();

      trigger.click();
      fixture.detectChanges();
      expect(dom.querySelector('.dropdown-menu.show')).toBeTruthy();

      trigger.click();
      fixture.detectChanges();
      expect(dom.querySelector('.dropdown-menu')).toBeNull();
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
      expect(dom.querySelector('.dropdown-menu.show')).toBeTruthy();

      document.body.click();
      fixture.detectChanges();

      expect(dom.querySelector('.dropdown-menu')).toBeNull();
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
      const { fixture, dom } = render();

      dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
      fixture.detectChanges();

      const items = Array.from(dom.querySelectorAll('.dropdown-item')).map((a) =>
        a.textContent?.trim(),
      );
      expect(items).toEqual(['Shop', 'Wishlist', 'Single Product', 'Cart', 'Checkout']);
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
});
