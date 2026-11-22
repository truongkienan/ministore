/**
 * The DEVELOPMENT file, which `fileReplacements` swaps in for
 * `environment.ts` during `ng serve` and `ng build --configuration
 * development`. `ng test` uses this one too, which is why the specs assert the
 * localhost value.
 *
 * ABSOLUTE, AND A DIFFERENT ORIGIN FROM ng serve's 4200 — which works because
 * the gateway's CORS list has included the client since TASK-007. Production
 * is same-origin and therefore empty; see environment.ts.
 *
 * ALWAYS THE GATEWAY, NEVER A SERVICE PORT. customer-auth-service answers on
 * 8091, and calling it directly would work locally with nothing in front of
 * it: no token validation, no routing, no CORS policy. api.config.spec.ts
 * asserts no service port appears in any endpoint.
 */
export const environment = {
  production: false,
  apiBaseUrl: 'http://localhost:8090',
};
