import { Component } from '@angular/core';

/**
 * The shell footer — TASK-137.
 *
 * Static, and a component rather than markup in the shell only because the
 * task names it as one of the four. `mt-auto` is what pushes it to the bottom
 * of a short page, and it works because #layoutSidenav_content is a flex
 * column in the template's SCSS — moving this out of that container breaks the
 * positioning without changing the footer itself.
 */
@Component({
  selector: 'app-footer',
  templateUrl: './footer.html',
})
export class Footer {
  protected readonly year = new Date().getFullYear();
}
