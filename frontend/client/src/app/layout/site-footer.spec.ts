import { TestBed } from '@angular/core/testing';
import { SiteFooter } from './site-footer';

/**
 * The three things in the footer that could not be copied verbatim —
 * TASK-120.
 *
 * The template's footer contained an inline script, a licence-required
 * attribution, and a jQuery scroll animation. Each needed a decision, and each
 * has a test here rather than a comment alone.
 */
describe('SiteFooter', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [SiteFooter] }).compileComponents();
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
