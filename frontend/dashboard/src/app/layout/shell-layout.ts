import { Component, signal } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { Footer } from './footer';
import { Sidenav } from './sidenav';
import { Topnav } from './topnav';

/**
 * The dashboard shell — TASK-137's App, moved here by TASK-138.
 *
 * WHY IT MOVED: the login page must not render inside the sidenav. TASK-137 put
 * this markup straight in app.html, where every route gets it, and a login
 * screen framed by the navigation it has not yet earned would be absurd. The
 * template agrees — login.html uses #layoutAuthentication, a different wrapper
 * from the dashboard's #layoutSidenav, with its own styles in
 * src/scss/layout/_authentication.scss.
 *
 * So app.html is now a bare router outlet, /login and /change-password route to
 * components directly, and the seven dashboard routes are children of this one.
 * The code is TASK-137's unchanged; only its position in the route tree is new.
 *
 * THE COLLAPSE STATE CAME WITH IT, and still belongs at this level: the class
 * it drives, `sb-sidenav-toggled`, sits on the wrapper that contains both the
 * nav and the content. The topnav raises an event; it does not reach up and
 * toggle a class on an ancestor. That is the jQuery habit Q-009 removed —
 * scripts.js did exactly that with $("body").toggleClass(...) — and
 * reproducing it with an Angular ElementRef would have kept the shape while
 * changing the library.
 */
@Component({
  selector: 'app-shell-layout',
  imports: [RouterOutlet, Sidenav, Topnav, Footer],
  templateUrl: './shell-layout.html',
})
export class ShellLayout {
  /** Replaces jQuery's body.toggleClass in the template's scripts.js. */
  protected readonly sidenavCollapsed = signal(false);

  protected toggleSidenav(): void {
    this.sidenavCollapsed.update((collapsed) => !collapsed);
  }
}
