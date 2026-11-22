import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { App } from './app';

/**
 * That the shell composes — TASK-120, rewritten from TASK-119's version.
 *
 * TASK-119 asserted the template's markup directly, because all of it sat in
 * app.html as a verification surface. TASK-120 moved it into three components,
 * so those assertions belong to the component that owns each piece —
 * site-nav.spec.ts and site-footer.spec.ts carry them now. What is left here is
 * the composition: that the shell renders its three children with the router
 * outlet BETWEEN the navigation and the footer.
 *
 * TWO OF THE SEVEN TESTS FAILED WHEN THE COMPONENTS ARRIVED AND BOTH WERE
 * CORRECT. One asserted a flaticon glyph and one a demo button; both were part
 * of TASK-119's temporary surface and neither belongs to the shell. The
 * flaticon one is worth noting rather than just deleting: **flaticon's four
 * glyphs appear nowhere in the shell**, only in the home and about page
 * content, so its stylesheet is loaded and unused until TASK-124 builds those
 * sections.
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

  it('renders all three shell components', async () => {
    const dom = await render();

    expect(dom.querySelector('app-top-bar .bg-primary')).toBeTruthy();
    expect(dom.querySelector('app-site-nav nav#ftco-navbar')).toBeTruthy();
    expect(dom.querySelector('app-site-footer footer.ftco-footer')).toBeTruthy();
  });

  /**
   * THE EXPECTED RESULT, and the ordering is the whole of it: a route renders
   * INSIDE the shell. An outlet after the footer would still render every
   * route and would put page content below the footer on every page.
   */
  it('places the router outlet between the navigation and the footer', async () => {
    const dom = await render();

    const children = Array.from(dom.children).map((element) => element.tagName.toLowerCase());

    expect(children).toEqual(['app-top-bar', 'app-site-nav', 'router-outlet', 'app-site-footer']);
  });

  /** No duplicated markup: each piece appears once, not once per page. */
  it('renders each shell piece exactly once', async () => {
    const dom = await render();

    expect(dom.querySelectorAll('app-top-bar').length).toBe(1);
    expect(dom.querySelectorAll('nav#ftco-navbar').length).toBe(1);
    expect(dom.querySelectorAll('footer.ftco-footer').length).toBe(1);
    expect(dom.querySelectorAll('router-outlet').length).toBe(1);
  });

  /**
   * The loader is NOT in the shell. It lives inside <app-root> in index.html,
   * because the gap it covers is before Angular bootstraps — a component
   * rendering it would appear after the moment it exists to hide.
   */
  it('does not render the loader, which belongs to index.html', async () => {
    const dom = await render();

    expect(dom.querySelector('#ftco-loader')).toBeNull();
  });

  /** Q-010: nothing in the shell may depend on Bootstrap's JavaScript. */
  it('carries no Bootstrap JavaScript hooks anywhere in the shell', async () => {
    const dom = await render();

    expect(dom.querySelectorAll('[data-toggle]').length).toBe(0);
    expect(dom.querySelectorAll('[data-bs-toggle]').length).toBe(0);
  });
});
