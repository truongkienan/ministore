import { Component, input } from '@angular/core';
import { Breadcrumb } from '../layout/breadcrumb';

/* =============================================================================
   PLACEHOLDER — one component standing in for seven pages, TASK-137.
   =============================================================================

   The navigation renders from configuration and highlights the active route,
   and neither can be shown to work without routes to navigate to. TASK-139
   onwards build the real pages; until then each route renders this, naming
   which task replaces it.

   Named placeholder-page.ts so `grep -ri placeholder frontend/dashboard/src`
   finds it. It had a sibling, placeholder-permissions.ts, which TASK-138
   deleted on schedule when a real login replaced the hard-coded permission
   set; this is the remaining piece of TASK-137's scaffolding.
   ============================================================================= */
@Component({
  selector: 'app-placeholder-page',
  imports: [Breadcrumb],
  template: `
    <h1 class="mt-4">{{ title() }}</h1>
    <app-breadcrumb [trail]="['MiniStore dashboard', title()]" />

    <div class="card mb-4">
      <div class="card-body">
        This page is not built yet. {{ plannedIn() }} replaces it.
      </div>
    </div>
  `,
})
export class PlaceholderPage {
  readonly title = input.required<string>();
  readonly plannedIn = input.required<string>();
}
