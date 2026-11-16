import { TestBed } from '@angular/core/testing';
import { App } from './app';

/**
 * That the SB Admin shell renders — TASK-136.
 *
 * The expected result is "the shell visually matches the original SB Admin
 * layout", and a human has to judge the "visually" part. What a test CAN hold
 * is the structure underneath it: the class and id names the compiled SCSS
 * selects on. Rename any of them and the page silently loses its styling while
 * still rendering, which is the failure this guards.
 *
 * It also replaces the generated spec's `Hello, dashboard` assertion, which
 * TASK-136 invalidated by replacing the scaffold's placeholder markup. That
 * test failing was the correct outcome; leaving it failing, or deleting it
 * without putting something in its place, would not have been.
 *
 * NOT A SUBSTITUTE FOR LOOKING AT IT. These assertions would all pass against a
 * page whose stylesheet failed to load — the DOM would be right and the layout
 * would be unstyled. Verifying that is a browser's job, and this project's
 * build can only confirm the stylesheet is produced and non-empty.
 */
describe('App shell', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [App],
    }).compileComponents();
  });

  it('should create the app', () => {
    const fixture = TestBed.createComponent(App);
    expect(fixture.componentInstance).toBeTruthy();
  });

  /**
   * The four structural hooks the SCSS depends on. sb-topnav and sb-sidenav
   * carry the colours; #layoutSidenav and #layoutSidenav_content carry the
   * grid that puts the nav beside the content rather than above it.
   */
  it('renders the SB Admin layout structure', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    const dom = fixture.nativeElement as HTMLElement;

    expect(dom.querySelector('nav.sb-topnav')).toBeTruthy();
    expect(dom.querySelector('#layoutSidenav')).toBeTruthy();
    expect(dom.querySelector('#layoutSidenav_nav nav.sb-sidenav')).toBeTruthy();
    expect(dom.querySelector('#layoutSidenav_content main')).toBeTruthy();
    expect(dom.querySelector('.sb-sidenav-footer')).toBeTruthy();
  });

  /**
   * The navigation names the routes TASK-134's mapping identified, not the
   * template's demo pages. TASK-137 replaces these with configuration-driven
   * items carrying a required permission each.
   */
  it('lists the planned dashboard sections', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    const dom = fixture.nativeElement as HTMLElement;

    const links = Array.from(dom.querySelectorAll('.sb-sidenav-menu .nav-link'))
      .map((a) => a.textContent?.trim());

    expect(links).toEqual(
      expect.arrayContaining(['Dashboard', 'Orders', 'Products', 'Inventory', 'Customers']),
    );
  });

  /**
   * Every nav link carries an icon element, because the sidenav's grid places
   * .sb-nav-link-icon and the label side by side — a link without one renders
   * with its text misaligned against the others.
   */
  it('gives every navigation link an icon', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    const dom = fixture.nativeElement as HTMLElement;

    const links = Array.from(dom.querySelectorAll('.sb-sidenav-menu .nav-link'));
    expect(links.length).toBeGreaterThan(0);

    for (const link of links) {
      expect(link.querySelector('.sb-nav-link-icon i.fas')).toBeTruthy();
    }
  });

  /**
   * NOTHING DEPENDS ON BOOTSTRAP'S JAVASCRIPT — Q-009.
   *
   * The original shell uses four data-toggle="collapse" nav sections and one
   * data-toggle="dropdown" user menu. Both plugins were dropped with jQuery, so
   * a data-toggle attribute reappearing here means someone has pasted template
   * markup that cannot work: it renders, it looks right, and clicking it does
   * nothing. That is precisely the kind of silent breakage worth a test.
   */
  it('uses no Bootstrap JavaScript behaviours', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    const dom = fixture.nativeElement as HTMLElement;

    expect(dom.querySelectorAll('[data-toggle]').length).toBe(0);
    expect(dom.querySelectorAll('[data-bs-toggle]').length).toBe(0);
  });

  /** The routed views land here once TASK-137 defines the shell's routes. */
  it('provides a router outlet for routed views', async () => {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    const dom = fixture.nativeElement as HTMLElement;

    expect(dom.querySelector('#layoutSidenav_content router-outlet')).toBeTruthy();
  });
});
