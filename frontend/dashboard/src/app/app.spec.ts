import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { App } from './app';

/**
 * That the root is an outlet and nothing more — TASK-138.
 *
 * This file has shrunk twice. TASK-136 asserted the whole SB Admin layout here,
 * because all of it lived in app.html. TASK-137 split it into components and
 * these became composition tests. TASK-138 moved the composition into
 * ShellLayout so /login could render without a sidenav, taking the structural
 * assertions with it — they live in shell-layout.spec.ts now.
 *
 * WHAT IS LEFT IS WORTH ASSERTING RATHER THAN DELETING: that App renders a
 * router outlet and contributes no layout of its own. Putting shell markup back
 * here would quietly give the login page a sidenav again, and nothing else
 * would fail.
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
    return { fixture, dom: fixture.nativeElement as HTMLElement };
  }

  it('should create the app', async () => {
    const { fixture } = await render();
    expect(fixture.componentInstance).toBeTruthy();
  });

  it('renders a router outlet', async () => {
    const { dom } = await render();
    expect(dom.querySelector('router-outlet')).toBeTruthy();
  });

  /**
   * NO SHELL AT THE ROOT. The authentication pages depend on this: they route
   * directly, so anything the root renders unconditionally appears behind them.
   */
  it('contributes no layout of its own', async () => {
    const { dom } = await render();

    expect(dom.querySelector('#layoutSidenav')).toBeNull();
    expect(dom.querySelector('app-topnav')).toBeNull();
    expect(dom.querySelector('app-sidenav')).toBeNull();
    expect(dom.querySelector('app-footer')).toBeNull();
  });
});
