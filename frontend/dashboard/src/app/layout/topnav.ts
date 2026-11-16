import { Component, output, signal } from '@angular/core';
import { RouterLink } from '@angular/router';

/**
 * The top navigation — TASK-137, and where Q-009's deferred work comes due.
 *
 * The template drives two things here with Bootstrap's JavaScript: the user
 * menu via data-toggle="dropdown", and the sidebar toggle via jQuery in
 * src/js/scripts.js. Q-009 dropped both libraries, so both become Angular
 * state — which is what that decision was betting would be cheap, and this
 * component is the evidence either way.
 *
 * The toggle is an OUTPUT rather than internal state, because the class it
 * controls (`sb-sidenav-toggled`) belongs on the shell's wrapper, not on the
 * topnav. A component should not reach outside itself to toggle a class on an
 * ancestor; the shell owns that and listens.
 */
@Component({
  selector: 'app-topnav',
  // RouterLink is required for the brand's routerLink. WITHOUT IT the build
  // still succeeds and the attribute is treated as plain HTML, so the link
  // renders, looks right and navigates nowhere — caught only because the
  // import was missing when the template was written.
  imports: [RouterLink],
  templateUrl: './topnav.html',
})
export class Topnav {
  /** Raised when the hamburger is pressed; the shell collapses the sidenav. */
  readonly toggleSidenav = output<void>();

  /** The user menu, replacing Bootstrap's dropdown plugin. */
  protected readonly userMenuOpen = signal(false);

  protected toggleUserMenu(): void {
    this.userMenuOpen.update((open) => !open);
  }

  /**
   * Closes the menu when anything outside it is clicked.
   *
   * Bootstrap's dropdown did this for free. Without it the menu stays open
   * until the trigger is pressed again, which reads as a bug the first time a
   * user clicks elsewhere and it lingers.
   */
  protected closeUserMenu(): void {
    this.userMenuOpen.set(false);
  }
}
