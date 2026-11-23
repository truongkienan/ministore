import { ApplicationConfig, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideHttpClient, withFetch, withInterceptors } from '@angular/common/http';
import { provideRouter, withComponentInputBinding, withInMemoryScrolling } from '@angular/router';
import { routes } from './app.routes';
import { authInterceptor } from './core/auth.interceptor';
import { errorInterceptor } from './core/error.interceptor';
import { refreshInterceptor } from './core/refresh.interceptor';
import { provideSessionRestore } from './core/session-restore';
import { provideCartRestore } from './core/cart-restore';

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

    /*
     * THE INTERCEPTOR ORDER IS THE DESIGN — TASK-122.
     *
     * Angular runs interceptors left to right on the way out and unwinds them
     * right to left on the way back, so this ordering gives each one exactly
     * the view it needs:
     *
     *   errorInterceptor    outermost — sees an error only AFTER the refresh
     *                       interceptor has had its attempt, so a 401 that was
     *                       transparently repaired never reaches the shopper.
     *   refreshInterceptor  catches the 401, refreshes once, and calls next()
     *                       to retry.
     *   authInterceptor     innermost — attaches the token on the original
     *                       request AND on the retry, because the retry
     *                       re-enters the chain from the refresh interceptor
     *                       and passes through here again with the FRESH
     *                       token.
     *
     * That last point is why these are three files rather than the dashboard's
     * two: there, attach-and-refresh lived in one function, which had to
     * re-clone the retried request with the new token by hand. Here nothing
     * does, because the chain already does it.
     *
     * withFetch because the storefront talks to the gateway on a different
     * origin in development and fetch is the supported backend going forward;
     * XmlHttpRequest remains the default only for compatibility.
     */
    provideHttpClient(
      withFetch(),
      withInterceptors([errorInterceptor, refreshInterceptor, authInterceptor]),
    ),

    /*
     * Exchanges the surviving refresh token for a new access token before the
     * first render, because the access token is held in memory and a reload
     * drops it. See session-restore.ts for why this is awaited and why a
     * failure must NOT redirect.
     */
    provideSessionRestore(),

    /*
     * AFTER provideSessionRestore(), AND THE ORDER IS LOAD-BEARING — TASK-126.
     *
     * A signed-in shopper's cart is keyed by their authenticated subject, so
     * this request needs the access token that the session restore puts in
     * memory. Reversed, it would go out unauthenticated and load the GUEST
     * cart instead — the wrong cart, quietly, for exactly the shopper who has
     * both.
     */
    provideCartRestore(),
  ],
};
