import { ApplicationConfig, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideRouter, withComponentInputBinding, withInMemoryScrolling } from '@angular/router';
import { routes } from './app.routes';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),

    /*
     * BOTH ROUTER FEATURES ARE LOAD-BEARING, not conveniences — TASK-121.
     *
     * withComponentInputBinding: app.routes.ts passes each placeholder its
     * title and owning task through route `data`, and PlaceholderPage receives
     * them as input.required(). WITHOUT THIS, route data never reaches the
     * inputs — the required inputs stay unset and the page fails at RUNTIME
     * rather than at compile time, which is wiring that looks correct in both
     * files and works in neither. The dashboard's app.config.ts records being
     * caught by exactly this.
     *
     * withInMemoryScrolling: Angular KEEPS THE SCROLL OFFSET across navigation
     * by default. The template got a reset for free from full page loads, so
     * without this, clicking from the bottom of a long shop page to /cart
     * lands the user scrolled halfway down a short page with no obvious cause.
     * anchorScrolling is enabled for the same reason: the template's in-page
     * '#' jumps stop working once the router owns the URL fragment.
     */
    provideRouter(
      routes,
      withComponentInputBinding(),
      withInMemoryScrolling({
        scrollPositionRestoration: 'enabled',
        anchorScrolling: 'enabled',
      }),
    ),
  ],
};
