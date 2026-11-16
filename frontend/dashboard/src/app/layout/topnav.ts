import { Component, inject, output, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../core/auth.service';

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
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /** Raised when the hamburger is pressed; the shell collapses the sidenav. */
  readonly toggleSidenav = output<void>();

  /** Who is signed in, from the token's username claim. TASK-138. */
  protected readonly username = this.auth.username;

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

  /**
   * Signs out and returns to the login page — TASK-138.
   *
   * NAVIGATES WHETHER OR NOT THE SERVER-SIDE REVOKE SUCCEEDS, because
   * AuthService.logout clears the local session before it makes the call. A
   * user who presses Sign out must end up signed out; a network failure that
   * left them inside the dashboard would be the worst possible reading of
   * "the request did not go through".
   */
  protected signOut(): void {
    this.closeUserMenu();
    this.auth.logout().subscribe(() => {
      void this.router.navigate(['/login']);
    });
  }
}
