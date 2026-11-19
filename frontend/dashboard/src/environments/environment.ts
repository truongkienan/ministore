/**
 * THE PRODUCTION environment — TASK-146, and the naming reads backwards.
 *
 * This file is the DEFAULT, used by every build unless a configuration
 * replaces it. `environment.development.ts` is what swaps in during a
 * development build, through the `fileReplacements` entry `ng generate
 * environments` added to angular.json. So the unsuffixed file is production,
 * not the other way round — which is the Angular CLI's convention and the one
 * thing about this mechanism that catches people.
 *
 * `apiBaseUrl` IS RELATIVE, AND THAT IS NOT A GUESS ABOUT THE HOST. TASK-179's
 * own description is to write NGINX configuration "serving each Angular
 * application with SPA history fallback... and proxying of API paths", which
 * only makes sense if the SPA and the API answer on one origin. So the built
 * app calls its own origin and NGINX forwards `/api` to the gateway.
 *
 * TASK-178 IS THE TASK THAT DECIDES THIS, not this one — it exists to
 * "distinguish the three possible roles and choose deliberately". If it lands
 * on a separate API host, the absolute URL goes here and nothing else changes:
 * api.config.ts reads this value and every service composes its paths from it.
 */
export const environment = {
  production: true,

  /**
   * Empty means same-origin: `${apiBaseUrl}/api/v1/...` resolves to
   * `/api/v1/...`, which the browser sends to whatever host served the page.
   */
  apiBaseUrl: '',
};
