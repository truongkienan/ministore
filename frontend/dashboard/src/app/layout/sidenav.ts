import { Component, computed, inject } from '@angular/core';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { NAV_SECTIONS, NavSection } from '../core/nav.config';
import { PermissionService } from '../core/permission.service';

/**
 * The side navigation — TASK-137, and the component this task exists for.
 *
 * Renders NAV_SECTIONS, dropping every item whose requiredPermission the user
 * does not hold, and dropping a whole section when that leaves it empty: a
 * heading with nothing under it is worse than no heading, because it tells the
 * user something is missing without telling them what.
 *
 * A COMPUTED SIGNAL, so the navigation re-filters itself when the permission
 * set arrives. That matters at sign-in: TASK-138 grants permissions after the
 * shell has already rendered, and with a plain array the nav would stay empty
 * until something else happened to trigger change detection.
 *
 * routerLinkActive is what the template's `.nav-link.active` styling reacts to,
 * and it is why app.routes.ts defines the seven routes even though their
 * components are placeholders — without a route to match, nothing would ever
 * highlight.
 */
@Component({
  selector: 'app-sidenav',
  imports: [RouterLink, RouterLinkActive],
  templateUrl: './sidenav.html',
})
export class Sidenav {
  private readonly permissions = inject(PermissionService);

  /** Only the sections and items this user may use. */
  protected readonly sections = computed<readonly NavSection[]>(() =>
    NAV_SECTIONS
      .map((section) => ({
        ...section,
        items: section.items.filter((item) =>
          this.permissions.has(item.requiredPermission),
        ),
      }))
      .filter((section) => section.items.length > 0),
  );
}
