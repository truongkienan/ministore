/**
 * Where the dashboard sends its requests — TASK-138.
 *
 * Everything goes through the API gateway on 8090, never to a service port
 * directly. The gateway is what verifies the internal token and routes
 * /api/v1/auth/internal/** to internal-identity-service on 8092; calling 8092
 * from here would work in development and have nothing in front of it.
 *
 * A PLAIN CONSTANT, and deliberately not an environment file. TASK-146 is
 * "Dashboard build configuration", which is where the development/production
 * split belongs — adding half of it here would mean TASK-146 inherits a
 * structure it did not choose. The gateway already allows this origin:
 * SecurityConfig lists http://localhost:4201 among its CORS origins.
 */
export const API_BASE_URL = 'http://localhost:8090';

/** internal-identity-service's auth endpoints, as the gateway exposes them. */
export const INTERNAL_AUTH = {
  login: `${API_BASE_URL}/api/v1/auth/internal/login`,
  password: `${API_BASE_URL}/api/v1/auth/internal/password`,
  refresh: `${API_BASE_URL}/api/v1/auth/internal/refresh`,
  logout: `${API_BASE_URL}/api/v1/auth/internal/logout`,
} as const;
