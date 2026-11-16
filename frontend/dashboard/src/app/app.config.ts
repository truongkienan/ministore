import { ApplicationConfig, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { routes } from './app.routes';
import { providePlaceholderPermissions } from './core/placeholder-permissions';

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

    // PLACEHOLDER — remove this line in TASK-138, which grants permissions from
    // the internal token's `perms` claim instead. See placeholder-permissions.ts.
    providePlaceholderPermissions(),
  ],
};
