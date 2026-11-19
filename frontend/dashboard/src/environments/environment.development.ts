/**
 * THE DEVELOPMENT environment — TASK-146.
 *
 * Swapped in for `environment.ts` by the `fileReplacements` entry in
 * angular.json's development configuration. `ng serve` uses that configuration,
 * so this is what a developer actually runs against.
 *
 * ABSOLUTE, AND DELIBERATELY NOT PROXIED. `ng serve` runs on 4201 and the
 * gateway on 8090, so the two are different origins — but the gateway already
 * allows this one: SecurityConfig lists http://localhost:4201 among its CORS
 * origins, and TASK-138's probe confirmed the preflight answers 200 for it and
 * 403 for anything else.
 *
 * A proxy.conf.json would have made development same-origin too, and was
 * rejected: it would hide the CORS configuration that production does NOT
 * exercise (production is same-origin, so no preflight happens there at all).
 * Testing through the proxy would mean the one environment that needs CORS is
 * the one nobody ever runs.
 */
export const environment = {
  production: false,
  apiBaseUrl: 'http://localhost:8090',
};
