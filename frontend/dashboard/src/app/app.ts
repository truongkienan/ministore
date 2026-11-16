import { Component, signal } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { Footer } from './layout/footer';
import { Sidenav } from './layout/sidenav';
import { Topnav } from './layout/topnav';

/**
 * The dashboard shell — TASK-137.
 *
 * Reduced to composition: the sidenav, topnav and footer are components now,
 * and all this holds is the one piece of state that belongs to the shell
 * rather than to any of them — whether the sidenav is collapsed.
 *
 * THAT STATE LIVES HERE because the class it drives, `sb-sidenav-toggled`, sits
 * on the shell's own wrapper in the template's SCSS. The topnav raises an
 * event; it does not reach up and toggle a class on an ancestor. That is the
 * jQuery habit Q-009 removed — scripts.js did exactly that with
 * $("body").toggleClass("sb-sidenav-toggled") — and reproducing it with an
 * Angular ElementRef would have kept the shape while changing the library.
 */
@Component({
  imports: [RouterOutlet, Sidenav, Topnav, Footer],
  selector: 'app-root',
  styleUrl: './app.scss',
  templateUrl: './app.html',
})
export class App {
  /** Replaces jQuery's body.toggleClass in the template's scripts.js. */
  protected readonly sidenavCollapsed = signal(false);

  protected toggleSidenav(): void {
    this.sidenavCollapsed.update((collapsed) => !collapsed);
  }
}
