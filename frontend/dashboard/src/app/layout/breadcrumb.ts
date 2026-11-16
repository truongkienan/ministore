import { Component, input } from '@angular/core';

/**
 * The page breadcrumb — TASK-137.
 *
 * Takes its trail as an input rather than deriving it from the router, which
 * is the choice worth explaining. Deriving would mean mapping URL segments to
 * labels, and the dashboard's URLs are not its labels: /orders/{uuid} would
 * render a raw UUID where a page wants "MS-20260921-0001". A page knows its own
 * trail; the router only knows its path.
 *
 * The last entry renders as `.active` and without a link, matching the
 * template and Bootstrap 4's breadcrumb styling.
 */
@Component({
  selector: 'app-breadcrumb',
  templateUrl: './breadcrumb.html',
})
export class Breadcrumb {
  /** Ordered, outermost first. The final entry is the current page. */
  readonly trail = input.required<readonly string[]>();
}
