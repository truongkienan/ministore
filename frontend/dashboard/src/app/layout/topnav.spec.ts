import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Topnav } from './topnav';

/**
 * The two behaviours Q-009 moved from Bootstrap's JavaScript to Angular state
 * — TASK-137.
 *
 * Both looked trivial when Q-009 was decided; these are what make that claim
 * checkable rather than asserted.
 */
describe('Topnav', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [Topnav],
      providers: [provideRouter([])],
    }).compileComponents();
  });

  function render() {
    const fixture = TestBed.createComponent(Topnav);
    fixture.detectChanges();
    return { fixture, dom: fixture.nativeElement as HTMLElement };
  }

  /** The sidebar toggle, replacing jQuery's body.toggleClass. */
  it('emits toggleSidenav when the hamburger is pressed', () => {
    const { fixture, dom } = render();

    let emitted = 0;
    fixture.componentInstance.toggleSidenav.subscribe(() => emitted++);

    dom.querySelector<HTMLButtonElement>('#sidebarToggle')!.click();

    expect(emitted).toBe(1);
  });

  /** The user menu, replacing Bootstrap's dropdown plugin. */
  it('opens and closes the user menu on its trigger', () => {
    const { fixture, dom } = render();

    expect(dom.querySelector('.dropdown-menu')).toBeNull();

    dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
    fixture.detectChanges();
    expect(dom.querySelector('.dropdown-menu.show')).toBeTruthy();

    dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
    fixture.detectChanges();
    expect(dom.querySelector('.dropdown-menu')).toBeNull();
  });

  /**
   * Bootstrap's dropdown closed on an outside click for free. Without this the
   * menu lingers, which reads as a bug the first time a user clicks elsewhere.
   */
  it('closes the user menu when something outside it is clicked', () => {
    const { fixture, dom } = render();

    dom.querySelector<HTMLAnchorElement>('.dropdown-toggle')!.click();
    fixture.detectChanges();
    expect(dom.querySelector('.dropdown-menu.show')).toBeTruthy();

    document.body.click();
    fixture.detectChanges();

    expect(dom.querySelector('.dropdown-menu')).toBeNull();
  });

  /** Nothing here may depend on Bootstrap's JavaScript — Q-009. */
  it('uses no Bootstrap JavaScript behaviours', () => {
    const { dom } = render();

    expect(dom.querySelectorAll('[data-toggle]').length).toBe(0);
    expect(dom.querySelectorAll('[data-bs-toggle]').length).toBe(0);
  });
});
