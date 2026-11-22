import { Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { SiteFooter } from './layout/site-footer';
import { SiteNav } from './layout/site-nav';
import { TopBar } from './layout/top-bar';

/**
 * The storefront shell — TASK-120.
 *
 * Composition only. The template repeated the top bar, navigation and footer
 * verbatim at the top and bottom of all ten pages; they are three components
 * now, with the router outlet between them, which is this task's expected
 * result: "every route renders inside the shared shell with no duplicated
 * markup."
 *
 * NO STATE HERE, DELIBERATELY. The navigation owns its own open/closed signals
 * because the classes they drive sit on its own elements — unlike the
 * dashboard's shell, where TASK-137 had to hold the collapse state because
 * `sb-sidenav-toggled` belongs on a wrapper the topnav does not contain. If
 * something arrives here later it is worth asking whether it belongs in one of
 * the three instead.
 *
 * The loader is NOT a child of this component. It lives inside <app-root> in
 * index.html, because the gap it covers is before Angular bootstraps and no
 * component exists then — see the comment there.
 *
 * `title` is gone: it was the scaffold's, used only by the `Hello, client`
 * heading TASK-119 removed.
 */
@Component({
  imports: [RouterOutlet, TopBar, SiteNav, SiteFooter],
  selector: 'app-root',
  styleUrl: './app.scss',
  templateUrl: './app.html',
})
export class App {}
