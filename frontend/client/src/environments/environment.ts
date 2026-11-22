/**
 * THIS IS THE PRODUCTION FILE. The naming reads backwards and it is the one
 * trap in this mechanism — `environment.development.ts` REPLACES this one in
 * development, via `fileReplacements` in angular.json. Editing this file
 * expecting to change local behaviour changes production instead.
 *
 * apiBaseUrl IS DELIBERATELY EMPTY, meaning same-origin: `/api/v1/...` goes to
 * whatever host served the page. That is the architecture TASK-179 describes
 * ("proxying of API paths"), and it is the same choice TASK-146 made for the
 * dashboard. TASK-178 owns the decision about NGINX's role; if it decides the
 * API lives on another host, this one line changes.
 */
export const environment = {
  production: true,
  apiBaseUrl: '',
};
