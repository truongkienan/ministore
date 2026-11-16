import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { App } from './app';
import { PermissionService } from './core/permission.service';

/**
 * That the shell composes — TASK-137, rewritten from TASK-136's version.
 *
 * TASK-136 asserted the SB Admin markup directly, because all of it lived in
 * app.html. TASK-137 moved the sidenav, topnav and footer into components, so
 * those assertions now belong to the component that owns each piece —
 * sidenav.spec.ts and topnav.spec.ts carry them. What is left here is the
 * composition itself: that the shell renders its three children inside the
 * structure the compiled SCSS selects on, and that the collapse state it owns
 * actually reaches the DOM.
 *
 * The six tests failing when the components arrived was the correct outcome.
 * They asserted a structure that had legitimately moved, and NullInjector is
 * what a composed shell says when its children need a Router nobody provided.
 */
describe('App shell', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [provideRouter([])],
    }).compileComponents();

    // The sidenav renders nothing without permissions, so the composition
    // assertions below would pass vacuously against an empty nav.
    TestBed.inject(PermissionService).grant([
      'order:read',
      'product:read',
      'inventory:read',
      'customer:read',
    ]);
  });

  async function render() {
    const fixture = TestBed.createComponent(App);
    await fixture.whenStable();
    fixture.detectChanges();
    return { fixture, dom: fixture.nativeElement as HTMLElement };
  }

  it('should create the app', async () => {
    const { fixture } = await render();
    expect(fixture.componentInstance).toBeTruthy();
  });

  /**
   * The ids and classes the template's SCSS selects on. #layoutSidenav and
   * #layoutSidenav_content carry the grid that puts the nav beside the content
   * rather than above it, so renaming either silently unstyles the page while
   * it still renders.
   */
  it('renders the SB Admin layout structure', async () => {
    const { dom } = await render();

    expect(dom.querySelector('app-topnav nav.sb-topnav')).toBeTruthy();
    expect(dom.querySelector('#layoutSidenav')).toBeTruthy();
    expect(dom.querySelector('#layoutSidenav_nav app-sidenav nav.sb-sidenav')).toBeTruthy();
    expect(dom.querySelector('#layoutSidenav_content main')).toBeTruthy();
    expect(dom.querySelector('#layoutSidenav_content app-footer footer')).toBeTruthy();
  });

  it('provides a router outlet for routed views', async () => {
    const { dom } = await render();
    expect(dom.querySelector('#layoutSidenav_content router-outlet')).toBeTruthy();
  });

  /**
   * THE SHELL'S OWN STATE, and the reason the toggle is an output on the
   * topnav rather than internal to it: the class belongs on this wrapper.
   *
   * This is Q-009's replacement for jQuery's
   * $("body").toggleClass("sb-sidenav-toggled"), so it is worth asserting that
   * the class actually lands rather than that a signal flipped.
   */
  it('collapses the sidenav when the topnav asks it to', async () => {
    const { fixture, dom } = await render();

    const layout = dom.querySelector('#layoutSidenav')!;
    expect(layout.classList.contains('sb-sidenav-toggled')).toBe(false);

    dom.querySelector<HTMLButtonElement>('#sidebarToggle')!.click();
    fixture.detectChanges();

    expect(layout.classList.contains('sb-sidenav-toggled')).toBe(true);
  });

  /** Nothing in the composed shell may depend on Bootstrap's JavaScript — Q-009. */
  it('uses no Bootstrap JavaScript behaviours', async () => {
    const { dom } = await render();

    expect(dom.querySelectorAll('[data-toggle]').length).toBe(0);
    expect(dom.querySelectorAll('[data-bs-toggle]').length).toBe(0);
  });
});
