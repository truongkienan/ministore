import { Route } from '@angular/router';
import { routes } from '../app.routes';
import { environment } from '../../environments/environment';
import { API_BASE_URL, INTERNAL_AUTH } from './api.config';
import { PlaceholderPage } from '../pages/placeholder-page';

/**
 * That the build configuration reaches the code — TASK-146.
 *
 * WHAT A UNIT TEST CAN AND CANNOT SHOW HERE. The expected result is "a
 * production build succeeds and targets the configured API URL", and the
 * artifact is the bundle — which no test running inside the bundle can inspect.
 * Vitest runs against the DEVELOPMENT environment, because that is the
 * configuration `ng test` uses, so these assertions prove the WIRING: the URL
 * derives from `environment` rather than from a literal.
 *
 * The other half is verified against the built output instead, by checking the
 * production bundle contains the production value and no `localhost:8090`.
 * That is recorded as a build check rather than implied, because a
 * misconfigured `fileReplacements` would leave the build succeeding while
 * shipping a developer's localhost.
 */
describe('api.config', () => {
  /**
   * THE ASSERTION THAT MATTERS: derived, not literal.
   *
   * A hard-coded host would pass any test comparing it to that same host, so
   * the comparison is against `environment` — the thing the build swaps.
   */
  it('takes the base URL from the environment', () => {
    expect(API_BASE_URL).toBe(environment.apiBaseUrl);
  });

  /** `ng test` uses the development configuration, so this is the dev value. */
  it('resolves to the development gateway under test', () => {
    expect(environment.production).toBe(false);
    expect(API_BASE_URL).toBe('http://localhost:8090');
  });

  /**
   * Every endpoint composes from the same base, so one change moves all of
   * them. A path that hard-coded its own host would not.
   */
  it('composes every auth endpoint from that base', () => {
    for (const url of Object.values(INTERNAL_AUTH)) {
      expect(url.startsWith(API_BASE_URL)).toBe(true);
      expect(url).toContain('/api/v1/auth/internal/');
    }
  });

  /** The gateway, never a service port — TASK-138's rule, still true. */
  it('addresses no service port directly', () => {
    for (const url of Object.values(INTERNAL_AUTH)) {
      for (const port of ['8091', '8092', '8094', '8095', '8096', '8097', '8098', '8099']) {
        expect(url).not.toContain(port);
      }
    }
  });
});

/**
 * That every page is lazily loaded — TASK-146.
 *
 * All eleven were eagerly imported, so the initial bundle carried every page
 * whether or not it was visited: 652 kB against the scaffold's own 500 kB
 * warning budget. Splitting them brought it to 492 kB, under the budget with no
 * change to the budget itself.
 *
 * THIS TEST EXISTS BECAUSE THE REGRESSION IS INVISIBLE. Adding `component:
 * SomePage` to a new route compiles, runs, and passes every other test — it
 * just quietly puts that page back in the initial bundle, and the budget
 * warning returns only once enough of them accumulate.
 */
describe('route loading', () => {
  const shellChildren: Route[] = routes.find((route) => route.children !== undefined)?.children ?? [];
  const topLevel: Route[] = routes.filter((route) => route.children === undefined);

  it('finds the routes it depends on, rather than passing vacuously', () => {
    expect(topLevel.length).toBeGreaterThan(0);
    expect(shellChildren.length).toBeGreaterThan(0);
  });

  it('loads every page lazily, with no eager component', () => {
    for (const route of [...topLevel, ...shellChildren]) {
      expect(route.component, `route "${route.path}" is eagerly loaded`).toBeUndefined();
      expect(route.loadComponent, `route "${route.path}" has no loader`).toBeDefined();
    }
  });

  /**
   * NO ROUTE SERVES THE PLACEHOLDER ANY MORE — TASK-205, and a break probe is
   * why this exists.
   *
   * Reverting `/customers` to `PlaceholderPage` broke NOTHING: the test above
   * only asks that a loader exists, and `customers-page.spec.ts` constructs the
   * component directly rather than routing to it. So the dashboard could lose a
   * whole page to a one-line change with a green suite — which is how
   * `/customers` and `/` came to sit on placeholders for an entire phase in the
   * first place (v11.17, v11.18).
   *
   * EMPTY, NOT A LIST, because TASK-204 and TASK-205 filled the last two: every
   * dashboard route now has a real page. If a later task adds a route ahead of
   * its page, this fails and the right move is to name it here with the task
   * that owns it — deliberately, which is the whole point.
   *
   * The component is RESOLVED rather than compared by loader identity: that is
   * the only thing reachable from here, and it also catches a route that writes
   * its own inline import of the placeholder. The client's
   * `app.routes.spec.ts` does the same, for the same reason.
   *
   * BY IDENTITY, NOT BY `.name`, AND THE FIRST VERSION GOT THAT WRONG. It
   * compared `loaded.name === 'PlaceholderPage'` and caught nothing — because
   * **Angular's compiler renames the class with a leading underscore**. The
   * resolved components are `_HomePage`, `_CustomersPage`, `_PlaceholderPage`,
   * so an exact comparison against the authored name never matches and the
   * assertion passed for every possible route table. Found by a break probe
   * reporting UNCAUGHT, then by printing what the loaders actually resolve to.
   *
   * Comparing the class itself cannot drift that way, and it is what the
   * client's spec already does.
   */
  it('leaves no route on the placeholder except the 404', async () => {
    const placeholders: string[] = [];

    for (const route of [...topLevel, ...shellChildren]) {
      const loaded = await (route.loadComponent as () => Promise<unknown> | unknown)();
      if (loaded === PlaceholderPage) {
        placeholders.push(route.path ?? '(root)');
      }
    }

    /*
     * THE WILDCARD IS THE ONE LEGITIMATE USER, and a first version of this test
     * forgot it and failed on a correct route table. `**` renders TASK-134's
     * 404 mapping through the placeholder — a signed-in user who mistypes a URL
     * gets "page not found" inside the shell, with navigation to get out with.
     *
     * Asserted as an EXACT list rather than filtered out, so adding a second
     * placeholder route fails here and has to be justified. That is the whole
     * point: `/` and `/customers` sat on placeholders for an entire phase
     * (v11.17, v11.18) with nothing to notice.
     */
    expect(placeholders).toEqual(['**']);
  });

  /**
   * NOT VACUOUS — the loaders must actually resolve to components, or the check
   * above passes by never comparing anything. The second assertion is the one
   * that would have caught the `.name` mistake: it proves the resolved value is
   * the real class, which is what identity comparison needs.
   */
  it('resolves every loader to a real component class', async () => {
    for (const route of [...topLevel, ...shellChildren]) {
      const loaded = await (route.loadComponent as () => Promise<unknown> | unknown)();

      expect(typeof loaded, `route "${route.path}" resolved to nothing`).toBe('function');
    }

    // And the comparison target is itself a class, so `=== PlaceholderPage`
    // above is comparing against something rather than undefined.
    expect(typeof PlaceholderPage).toBe('function');
  });

  /**
   * The shell and the guard stay EAGER, deliberately. The shell renders on
   * every dashboard route, so deferring it adds a wait before first paint; and
   * a lazily-loaded guard would have to be fetched before it could refuse
   * anyone, which is the wrong order for a check.
   */
  it('keeps the shell and its guard eager', () => {
    const shell = routes.find((route) => route.children !== undefined);

    expect(shell?.component).toBeDefined();
    expect(shell?.loadComponent).toBeUndefined();
    expect(shell?.canActivate?.length).toBeGreaterThan(0);
  });
});
