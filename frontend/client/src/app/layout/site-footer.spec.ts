import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { Router, RouterLink, provideRouter } from '@angular/router';
import { SiteFooter } from './site-footer';
import { routes } from '../app.routes';

/**
 * The three things in the footer that could not be copied verbatim —
 * TASK-120 — plus the four links TASK-121 routed and the twelve it did not.
 *
 * The template's footer contained an inline script, a licence-required
 * attribution, and a jQuery scroll animation. Each needed a decision, and each
 * has a test here rather than a comment alone.
 */
describe('SiteFooter', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [SiteFooter],
      providers: [provideRouter(routes)],
    }).compileComponents();
  });

  function render() {
    const fixture = TestBed.createComponent(SiteFooter);
    fixture.detectChanges();
    return { fixture, dom: fixture.nativeElement as HTMLElement };
  }

  /**
   * THE INLINE SCRIPT. The template had
   * `<script>document.write(new Date().getFullYear());</script>`, which Angular
   * does not execute in a template — so a verbatim copy would render nothing
   * where the year belongs. Worse, had it run after load, `document.write`
   * replaces the whole document and blanks the page.
   */
  it('renders the current year from an expression, not a script', () => {
    const { dom } = render();

    expect(dom.textContent).toContain(String(new Date().getFullYear()));
    expect(dom.querySelector('script')).toBeNull();
  });

  /**
   * THE ATTRIBUTION IS A LICENCE CONDITION. The template's own comment: "Link
   * back to Colorlib can't be removed. Template is licensed under CC BY 3.0."
   * CC BY requires attribution, so this is not decoration to tidy away.
   */
  it('keeps the Colorlib attribution the licence requires', () => {
    const { dom } = render();

    const link = dom.querySelector<HTMLAnchorElement>('a[href="https://colorlib.com"]');
    expect(link).toBeTruthy();
    expect(link!.textContent?.trim()).toBe('Colorlib');
    expect(dom.textContent).toContain('All rights reserved');
  });

  /** An external link in a new tab needs rel=noopener. */
  it('opens the attribution safely', () => {
    const { dom } = render();
    const link = dom.querySelector<HTMLAnchorElement>('a[href="https://colorlib.com"]')!;

    expect(link.getAttribute('target')).toBe('_blank');
    expect(link.getAttribute('rel')).toContain('noopener');
  });

  /**
   * AND IT MUST STAY OUTSIDE THE ROUTER — TASK-121. The attribution is
   * external, so a routerLink would route internally, land the user on this
   * app's 404, and break the CC BY condition while still looking like a
   * working link. The failure mode is the worst kind: nothing errors and the
   * licence quietly stops being satisfied.
   *
   * Asserted against the DIRECTIVE, not against the markup. `innerHTML` never
   * contains the string "routerLink" — Angular compiles the attribute away —
   * so a text search here would pass whatever the template said.
   */
  it('leaves the attribution outside the router', () => {
    const { fixture, dom } = render();

    const routed = fixture.debugElement
      .queryAll(By.directive(RouterLink))
      .map((node) => node.nativeElement as HTMLAnchorElement);
    const colorlib = dom.querySelector<HTMLAnchorElement>('a[href="https://colorlib.com"]')!;

    expect(routed.length, 'RouterLink is not in use at all, so this proves nothing').toBe(4);
    expect(routed).not.toContain(colorlib);
    expect(colorlib.getAttribute('href')).toBe('https://colorlib.com');
  });

  /**
   * THE FOUR LINKS TASK-121 ROUTED: Shop, About and Contact Us in the Menu
   * column, and Contact in the Help column. A resolved href is the evidence
   * the directive ran — RouterLink without it in `imports` renders no href at
   * all and silently does nothing (v11.15).
   */
  it('routes the four links that have real destinations', () => {
    const { dom } = render();
    const routed = Array.from(dom.querySelectorAll<HTMLAnchorElement>('a[href^="/"]')).map((a) => ({
      href: a.getAttribute('href'),
      label: a.textContent?.trim(),
    }));

    expect(routed).toEqual([
      { href: '/shop', label: 'Shop' },
      { href: '/about', label: 'About' },
      { href: '/contact', label: 'Contact Us' },
      { href: '/contact', label: 'Contact' },
    ]);
  });

  /** Each one must be a path the router actually serves, not a plausible guess. */
  it('points only at paths the router serves', async () => {
    const { dom } = render();
    const router = TestBed.inject(Router);

    const hrefs = Array.from(dom.querySelectorAll<HTMLAnchorElement>('a[href^="/"]')).map(
      (a) => a.getAttribute('href')!,
    );
    expect(hrefs.length).toBe(4);

    for (const href of hrefs) {
      await router.navigateByUrl(href);

      expect(
        router.routerState.snapshot.root.firstChild?.routeConfig?.path,
        `${href} fell through to the 404`,
      ).not.toBe('**');
    }
  });

  /**
   * THE FIVE HELP LINKS THAT STAY UNROUTED, and why they are a test rather
   * than an oversight. No task in any phase builds a shipping, returns, terms,
   * privacy or FAQ page and no service supplies their content, so a route here
   * would link to a placeholder nothing will ever replace. If one of them
   * acquires an owner later, this test is where the decision is recorded.
   */
  it('leaves the five content-less help links unrouted', () => {
    const { dom } = render();

    /*
     * SCOPED TO THE HELP COLUMN DELIBERATELY. An unscoped `a[href="#"]` sweep
     * also collects the template's placeholder phone and email, which are a
     * different decision with a different reason (TASK-120 left them as found:
     * an obviously fake contact beats a plausible wrong one). Lumping them in
     * made this assertion fail on its first run, and widening it to seven
     * would have hidden what it is actually about.
     */
    const help = Array.from(dom.querySelectorAll('.ftco-footer-widget')).find(
      (widget) => widget.querySelector('.ftco-heading-2')?.textContent?.trim() === 'Help',
    )!;
    expect(help, 'the Help column was not found, so this proves nothing').toBeTruthy();

    const unrouted = Array.from(help.querySelectorAll<HTMLAnchorElement>('a[href="#"]')).map((a) =>
      a.textContent?.trim(),
    );

    expect(unrouted).toEqual([
      'Shipping Information',
      'Returns & Exchange',
      'Terms & Conditions',
      'Privacy Policy',
      'FAQs',
    ]);
  });

  /**
   * The placeholder phone and email stay as the template had them — TASK-120's
   * call, unchanged by routing. Neither is a destination inside this app, so
   * neither becomes a routerLink.
   */
  it('leaves the placeholder contact details alone', () => {
    const { dom } = render();
    const contact = Array.from(dom.querySelectorAll('.block-23 a')).map((a) => ({
      href: a.getAttribute('href'),
      text: a.textContent?.trim(),
    }));

    expect(contact).toEqual([
      { href: '#', text: '+2 392 3929 210' },
      { href: '#', text: 'info@yourdomain.com' },
    ]);
  });

  /**
   * No template page filenames survive. A leftover `href="about.html"` would
   * trigger a full page reload onto a file the build does not emit, which
   * looks like a broken server rather than a broken link.
   */
  it('links to no template page filenames', () => {
    const { dom } = render();

    expect(dom.innerHTML).not.toContain('.html');
  });

  /**
   * THE SCROLL-TO-TOP. main.js animated it with jQuery; Q-010 dropped jQuery,
   * so it uses the platform's smooth scrolling — which also honours
   * prefers-reduced-motion, as the jQuery version did not.
   */
  it('scrolls to the top without navigating', () => {
    const { dom } = render();
    const scrollTo = vi.spyOn(window, 'scrollTo').mockImplementation(() => undefined);

    const icon = dom.querySelector<HTMLAnchorElement>('.mouse-icon')!;
    const event = new MouseEvent('click', { bubbles: true, cancelable: true });
    icon.dispatchEvent(event);

    expect(scrollTo).toHaveBeenCalledWith({ top: 0, behavior: 'smooth' });
    // href="#" would otherwise jump and leave a '#' in the URL.
    expect(event.defaultPrevented).toBe(true);
  });

  it('renders the four footer widgets', () => {
    const { dom } = render();

    expect(dom.querySelectorAll('.ftco-footer-widget').length).toBe(4);
    const headings = Array.from(dom.querySelectorAll('.ftco-heading-2')).map((h) =>
      h.textContent?.trim(),
    );
    expect(headings).toEqual(['Vegefoods', 'Menu', 'Help', 'Have a Questions?']);
  });

  /**
   * The footer's "Journal" link pointed at the blog, which TASK-117 dropped —
   * no blog service, no posts table (v11.26). Removing the link rather than
   * leaving it pointing at nothing.
   */
  it('offers no journal or blog link', () => {
    const { dom } = render();

    expect(dom.textContent).not.toContain('Journal');
    expect(dom.textContent).not.toContain('Blog');
  });

  /**
   * `ftco-animate` is the scroll-reveal fade's hook, left in place but inert:
   * Q-010 assigned the fade to be rebuilt and TASK-124 onwards owns it. Kept
   * so the markup stays where that task will expect it.
   */
  it('keeps the animate hooks for the fade TASK-124 rebuilds', () => {
    const { dom } = render();

    expect(dom.querySelectorAll('.ftco-animate').length).toBe(3);
  });
});
