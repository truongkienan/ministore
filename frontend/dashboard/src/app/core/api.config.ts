import { environment } from '../../environments/environment';

/**
 * Where the dashboard sends its requests — TASK-138, configured by TASK-146.
 *
 * Everything goes through the API gateway, never to a service port directly.
 * The gateway is what verifies the internal token and routes each path to its
 * service; calling a service port from here would work in development and have
 * nothing in front of it.
 *
 * THE VALUE NOW COMES FROM THE ENVIRONMENT, which is what TASK-138's comment
 * here promised: "A PLAIN CONSTANT, and deliberately not an environment file.
 * TASK-146 is 'Dashboard build configuration', which is where the
 * development/production split belongs — adding half of it here would mean
 * TASK-146 inherits a structure it did not choose." That promise is kept: the
 * structure is the Angular CLI's own `fileReplacements`, chosen by this task.
 *
 * Development is absolute (http://localhost:8090, a different origin from
 * ng serve's 4201, which the gateway's CORS list allows). Production is
 * EMPTY — same-origin, so `/api/v1/...` goes to whatever host served the page,
 * which is the architecture TASK-179's "proxying of API paths" describes.
 *
 * SO A HARD-CODED HOST IN THIS FILE IS NOW A BUG, not a shortcut: it would
 * survive the build untouched and ship a developer's localhost to production.
 * api.config.spec.ts asserts the value derives from `environment`.
 */
export const API_BASE_URL = environment.apiBaseUrl;

/** internal-identity-service's auth endpoints, as the gateway exposes them. */
export const INTERNAL_AUTH = {
  login: `${API_BASE_URL}/api/v1/auth/internal/login`,
  password: `${API_BASE_URL}/api/v1/auth/internal/password`,
  refresh: `${API_BASE_URL}/api/v1/auth/internal/refresh`,
  logout: `${API_BASE_URL}/api/v1/auth/internal/logout`,
} as const;
