import { ApplicationConfig, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideHttpClient, withFetch, withInterceptors } from '@angular/common/http';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { routes } from './app.routes';
import { authInterceptor } from './core/auth.interceptor';
import { provideSessionRestore } from './core/session-restore';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),

    /*
     * withComponentInputBinding is load-bearing, not a convenience — TASK-137.
     *
     * app.routes.ts passes each placeholder its title through route `data`, and
     * PlaceholderPage receives them as input.required(). WITHOUT this, route
     * data never reaches the inputs: the required inputs stay unset and the
     * page fails at runtime rather than at compile time, which is the kind of
     * wiring that looks correct in both files and works in neither.
     */
    provideRouter(routes, withComponentInputBinding()),

    /*
     * TASK-138. withFetch because the dashboard talks to the gateway on a
     * different origin and fetch is the supported backend going forward;
     * XmlHttpRequest remains the default only for compatibility.
     *
     * withInterceptors is TASK-140: authInterceptor attaches the session token
     * to gateway requests, so the six user-management calls — and everything
     * TASK-141 onwards adds — do not each set the header by hand.
     */
    provideHttpClient(withFetch(), withInterceptors([authInterceptor])),

    /*
     * TASK-138, replacing TASK-137's providePlaceholderPermissions().
     *
     * The permission set now comes from a real token's `perms` claim rather
     * than a hard-coded array, and placeholder-permissions.ts is deleted. This
     * restores it from sessionStorage on start so a page refresh does not leave
     * a signed-in user looking at an empty sidenav.
     */
    provideSessionRestore(),
  ],
};
