import { Route } from '@angular/router';
import { routes } from '../app.routes';
import { NAV_SECTIONS, NavItem } from './nav.config';
import { REQUIRED_PERMISSION } from './permission.guard';

/**
 * That nav.config.ts and app.routes.ts agree about every permission —
 * TASK-139.
 *
 * THIS TEST IS THE PRICE OF A DELIBERATE DUPLICATION. The permission a page
 * needs is written twice: once per nav item, once per route. Deriving the
 * route's from NAV_SECTIONS instead would be DRY-er and worse — /unauthorised,
 * the wildcard and every future detail route (/orders/:id) have no nav item,
 * so each would need a special case, and a special case in a guard is a door.
 *
 * So the strings are duplicated and the drift is caught here instead. Same
 * shape as TopicDeclarationTest and ChangeLogVersionTest in `common`: two
 * files that must agree, plus a test that fails when they stop.
 *
 * THE FAILURE IT EXISTS FOR is quiet in both directions. A nav item whose
 * permission is loosened shows a link the guard then refuses — the user sees a
 * menu entry that bounces them to a 403. A route whose permission is loosened
 * opens a page the nav never offers, reachable by anyone who types the URL.
 * Neither throws; both look fine in the file you are editing.
 */
describe('nav config and route data agree', () => {
  /** Every child of the shell, which is where the guarded routes live. */
  const shellChildren: Route[] = routes.find((route) => route.children !== undefined)?.children ?? [];

  /** '/orders' in nav.config.ts is 'orders' in app.routes.ts. */
  function routeFor(navItem: NavItem): Route | undefined {
    const path = navItem.route === '/' ? '' : navItem.route.replace(/^\//, '');
    return shellChildren.find((child) => child.path === path);
  }

  const allNavItems: NavItem[] = NAV_SECTIONS.flatMap((section) => [...section.items]);

  it('finds the fixture it depends on, rather than passing vacuously', () => {
    // Without this, renaming every route would empty shellChildren and the
    // per-item tests below would iterate nothing and all pass.
    expect(allNavItems.length).toBeGreaterThan(0);
    expect(shellChildren.length).toBeGreaterThan(0);
  });

  it('gives every nav item a route that exists', () => {
    for (const item of allNavItems) {
      expect(routeFor(item), `no route for nav item "${item.label}" (${item.route})`).toBeDefined();
    }
  });

  /** THE ASSERTION THIS FILE EXISTS FOR. */
  it('declares the same permission in both files for every nav item', () => {
    for (const item of allNavItems) {
      const route = routeFor(item);

      expect(
        route?.data?.[REQUIRED_PERMISSION],
        `"${item.label}" requires ${item.requiredPermission} in nav.config.ts`,
      ).toBe(item.requiredPermission);
    }
  });

  /**
   * A route reachable from the menu must be guarded, and the guard is on the
   * shell parent — so what matters is that the parent has it, not each child.
   */
  it('guards the shell, so every child inherits the check', () => {
    const shell = routes.find((route) => route.children !== undefined);

    expect(shell?.canActivate?.length).toBeGreaterThan(0);
  });

  /**
   * /unauthorised must NOT declare a permission, or the 403 page redirects to
   * itself and a refused user sees an infinite bounce rather than an
   * explanation.
   */
  it('leaves the 403 page itself unguarded by permission', () => {
    const unauthorised = shellChildren.find((child) => child.path === 'unauthorised');

    expect(unauthorised).toBeDefined();
    expect(unauthorised?.data?.[REQUIRED_PERMISSION]).toBeUndefined();
  });

  /** The same, for the wildcard: a mistyped URL should not read as a refusal. */
  it('leaves the wildcard unguarded by permission', () => {
    const wildcard = shellChildren.find((child) => child.path === '**');

    expect(wildcard).toBeDefined();
    expect(wildcard?.data?.[REQUIRED_PERMISSION]).toBeUndefined();
  });

  /**
   * Any OTHER route carrying a permission must use a string a nav item also
   * uses — not as a rule against new permissions, but because a typo
   * ('product:raed') produces a route nobody can ever open, silently.
   */
  it('uses no permission string that appears nowhere in the nav config', () => {
    const known = new Set(allNavItems.map((item) => item.requiredPermission));

    for (const child of shellChildren) {
      const declared = child.data?.[REQUIRED_PERMISSION];
      if (typeof declared === 'string') {
        expect(known, `route "${child.path}" declares an unknown permission`).toContain(declared);
      }
    }
  });

  /** An empty string would be a misconfiguration the guard fails closed on. */
  it('declares no empty permission strings', () => {
    for (const child of shellChildren) {
      const declared = child.data?.[REQUIRED_PERMISSION];
      if (declared !== undefined) {
        expect(typeof declared).toBe('string');
        expect((declared as string).length).toBeGreaterThan(0);
      }
    }
  });
});
