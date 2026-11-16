import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { PermissionService } from '../core/permission.service';
import { ShellLayout } from './shell-layout';

/**
 * That the shell composes — TASK-137's app.spec.ts, moved here by TASK-138.
 *
 * These assertions have now moved twice, and both moves were correct. TASK-136
 * wrote them against app.html, where the whole SB Admin layout lived. TASK-137
 * split that into components and they became composition tests. TASK-138 moved
 * the composition itself out of App and into ShellLayout, so the login page
 * could render without a sidenav — so the tests followed the markup again.
 *
 * The lesson worth keeping: a test that breaks because its subject moved is
 * doing its job. Both times the failure was the first signal that the structure
 * had changed, and both times the fix was to follow it rather than to loosen
 * the assertion.
 */
describe('ShellLayout', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ShellLayout],
      providers: [
        provideRouter([]),
        // Topnav injects AuthService for the username and sign-out, which needs
        // an HttpClient even though nothing here makes a request.
        provideHttpClient(),
        provideHttpClientTesting(),
      ],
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
    const fixture = TestBed.createComponent(ShellLayout);
    await fixture.whenStable();
    fixture.detectChanges();
    return { fixture, dom: fixture.nativeElement as HTMLElement };
  }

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

  it('provides a router outlet for its child routes', async () => {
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
