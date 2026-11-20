import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { App } from './app';

/**
 * That the template's assets reach the markup — TASK-119.
 *
 * REPLACES THE SCAFFOLD'S GENERATED TEST, which asserted a `Hello, client`
 * heading this task removed. That failure was the correct outcome, and v11.14
 * records the same thing happening to the dashboard: the test became structural
 * assertions rather than being deleted.
 *
 * WHAT NO TEST HERE CAN HOLD is the expected result's actual words — "looks
 * identical to the original static page". Every assertion below passes against
 * a page whose stylesheet failed to load entirely: correct DOM, no styling. The
 * built-in browser cannot reach a dev server started from this shell, so that
 * half is a human check and is recorded as one rather than implied — exactly
 * the limit TASK-136 hit.
 */
describe('App', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [provideRouter([])],
    }).compileComponents();
  });

  async function render() {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('creates the app', async () => {
    const fixture = TestBed.createComponent(App);
    expect(fixture.componentInstance).toBeTruthy();
  });

  /**
   * The classes the compiled theme selects on. `ftco-navbar-light` and
   * `ftco_navbar` are the template's own, so renaming either silently unstyles
   * the header while it still renders.
   */
  it('renders the template navbar with the classes the theme selects on', async () => {
    const dom = await render();

    const nav = dom.querySelector('nav#ftco-navbar');
    expect(nav).toBeTruthy();
    expect(nav!.classList.contains('ftco_navbar')).toBe(true);
    expect(nav!.classList.contains('ftco-navbar-light')).toBe(true);
    expect(dom.querySelector('.navbar-brand')?.textContent?.trim()).toBe('Vegefoods');
  });

  /**
   * THE REMAP TASK-117's AUDIT PROMISED. open-iconic was dropped — 152 kB of
   * CSS and font for one glyph used ten times — so `oi-menu` became
   * `ion-ios-menu`, a set already loaded for ten other glyphs.
   *
   * `oi-menu` must be ABSENT, not merely unused: it was the one glyph of thirty
   * the build could not resolve, and a stale reference renders as a blank box
   * with nothing logged anywhere.
   */
  it('uses the remapped menu glyph and no open-iconic reference', async () => {
    const dom = await render();

    expect(dom.querySelector('.ion-ios-menu')).toBeTruthy();
    expect(dom.querySelector('.oi-menu')).toBeNull();
    expect(dom.innerHTML).not.toContain('oi-menu');
    expect(dom.innerHTML).not.toContain('class="oi ');
  });

  /** One glyph from each surviving set, so a dropped stylesheet is visible. */
  it('references each of the three surviving icon sets', async () => {
    const dom = await render();

    expect(dom.querySelector('[class*="icon-"]')).toBeTruthy();
    expect(dom.querySelector('[class*="ion-ios-"]')).toBeTruthy();
    expect(dom.querySelector('[class*="flaticon-"]')).toBeTruthy();
  });

  /**
   * Q-010: no jQuery and no Bootstrap JavaScript, so nothing may depend on
   * either. `data-toggle` markup pasted in from the template would render,
   * look right, and do nothing — the inert shape TASK-137 was caught by.
   */
  it('carries no Bootstrap JavaScript hooks', async () => {
    const dom = await render();

    expect(dom.querySelectorAll('[data-toggle]').length).toBe(0);
    expect(dom.querySelectorAll('[data-bs-toggle]').length).toBe(0);
  });

  /**
   * The specificity check, as markup. `.btn.btn-primary` must be present so
   * the template's own green rule wins over Bootstrap's stock blue — the
   * reason styles.scss preserves the template's odd import order.
   */
  it('renders a themed button carrying both classes', async () => {
    const dom = await render();

    const button = dom.querySelector('a.btn.btn-primary');
    expect(button).toBeTruthy();
    expect(button!.classList.contains('btn')).toBe(true);
    expect(button!.classList.contains('btn-primary')).toBe(true);
  });

  it('provides a router outlet for the routes TASK-121 adds', async () => {
    const dom = await render();
    expect(dom.querySelector('router-outlet')).toBeTruthy();
  });
});
