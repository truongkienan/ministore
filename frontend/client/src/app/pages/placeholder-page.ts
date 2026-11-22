import { Component, input } from '@angular/core';

/* =============================================================================
   PLACEHOLDER — one component standing in for fourteen routes, TASK-121.
   =============================================================================

   This task's expected result is "navigation works without full page reloads",
   which cannot be demonstrated without somewhere to navigate TO. TASK-122
   onwards replace this one route at a time; each route names its own successor
   through `data.plannedIn`, so a page that is still a placeholder says which
   task owns it rather than leaving the reader to search the plan.

   ONE COMPONENT FOR ALL FOURTEEN, NOT FOURTEEN STUBS. TASK-137 took the same
   approach for the dashboard's seven routes and v11.15 records it working.
   The consequence is visible in the build and worth stating plainly: the
   bundle reports ONE lazy chunk rather than fourteen, so "feature bundles load
   on demand" is proven as a MECHANISM here and only becomes plural as real
   pages arrive. app.routes.spec.ts guards the mechanism so they arrive lazily.

   THE MARKUP IS THE TEMPLATE'S OWN PAGE-HEADING BAND, lifted from shop.html,
   so a route that is not built yet still looks like a page of this site rather
   than a blank screen — and the band is what TASK-124 onwards will build on.

   NOTE THE IMAGE PATH: `images/bg_1.jpg`, not `assets/images/bg_1.jpg`.
   angular.json maps `src/assets/images` to the output path `images`, which is
   why TASK-119 had no image paths to rewrite (v11.28). The wrong path renders
   a band with no background, logs nothing, and looks like a styling bug.
   ============================================================================= */
@Component({
  selector: 'app-placeholder-page',
  template: `
    <div class="hero-wrap hero-bread" style="background-image: url('images/bg_1.jpg');">
      <div class="container">
        <div class="row no-gutters slider-text align-items-center justify-content-center">
          <div class="col-md-9 text-center">
            <h1 class="mb-0 bread">{{ title() }}</h1>
          </div>
        </div>
      </div>
    </div>

    <section class="ftco-section">
      <div class="container text-center">
        <p class="mb-0">This page is not built yet. {{ plannedIn() }} replaces it.</p>
      </div>
    </section>
  `,
})
export class PlaceholderPage {
  /**
   * Both inputs arrive from route `data`, which only works because
   * app.config.ts passes withComponentInputBinding() to provideRouter.
   * Without it these stay unset and the page fails at runtime rather than at
   * compile time — the trap the dashboard's app.config.ts records.
   */
  readonly title = input.required<string>();
  readonly plannedIn = input.required<string>();
}
