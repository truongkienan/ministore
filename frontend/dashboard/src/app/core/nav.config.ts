/**
 * The dashboard's navigation, declared rather than written as markup — TASK-137.
 *
 * "Navigation renders from configuration and hides items the user may not use"
 * is this task's expected result, and both halves live here: the list below IS
 * the sidenav, and every entry declares the permission it requires.
 *
 * WHY CONFIGURATION RATHER THAN TEMPLATE. A nav item hard-coded in HTML has to
 * repeat its permission check in a structural directive beside it, and the two
 * drift: someone adds a link and forgets the check, and an ORDER_MANAGER sees a
 * products page they cannot open. Here the permission is a required field —
 * TypeScript refuses an item without one — so the check cannot be forgotten,
 * only chosen wrongly.
 *
 * THE PERMISSION STRINGS ARE REAL, not invented for the frontend. They are
 * `resource:action` pairs from internal-identity-service's seeded permissions
 * table (V2__seed_roles_and_permissions.sql), and they arrive in the browser as
 * the internal token's `perms` claim — docs/authentication.md gives the shape:
 *
 *   "perms": ["product:read", "product:update", "inventory:read"]
 *
 * So an item's requiredPermission is the exact string the token carries, with
 * no mapping layer in between to get wrong.
 *
 * READ, NEVER WRITE. Every permission here is a `:read`, because seeing a
 * section in the navigation is not permission to change anything in it. The
 * server enforces write permissions per endpoint; hiding a nav item is a
 * courtesy to the user, not a security boundary, and conflating the two would
 * invite someone to treat a hidden link as protection.
 */
export interface NavItem {
  /** Shown in the sidenav. */
  readonly label: string;

  /** A Font Awesome 5 class, e.g. `fa-tachometer-alt`. The template's icon set. */
  readonly icon: string;

  /** Router path, matching app.routes.ts. */
  readonly route: string;

  /**
   * The `resource:action` string the token must carry for this item to render.
   *
   * Required deliberately: an optional field would let an item ship with no
   * check at all, which is the failure this configuration exists to prevent.
   * An item everyone may see still names the permission that makes it
   * meaningful — the dashboard home requires `order:read`, because a user who
   * cannot read orders has nothing to see on it.
   */
  readonly requiredPermission: string;
}

/** A labelled group of items, matching the template's `sb-sidenav-menu-heading`. */
export interface NavSection {
  readonly heading: string;
  readonly items: readonly NavItem[];
}

/**
 * The seven routes TASK-134's page-to-route mapping identified, grouped as the
 * SB Admin sidenav groups them.
 *
 * FLAT WITHIN EACH SECTION. The original template nests sub-menus behind four
 * `data-toggle="collapse"` sections, which need Bootstrap's JavaScript — dropped
 * by Q-009. None of these seven needs nesting, so the structure is headings plus
 * links, which the template styles natively.
 */
export const NAV_SECTIONS: readonly NavSection[] = [
  {
    heading: 'Core',
    items: [
      {
        label: 'Dashboard',
        icon: 'fa-tachometer-alt',
        route: '/',
        requiredPermission: 'order:read',
      },
    ],
  },
  {
    heading: 'Commerce',
    items: [
      {
        label: 'Orders',
        icon: 'fa-shopping-cart',
        route: '/orders',
        requiredPermission: 'order:read',
      },
      {
        label: 'Products',
        icon: 'fa-box',
        route: '/products',
        requiredPermission: 'product:read',
      },
      {
        // TASK-142. Beside Products rather than under Administration: a
        // category is catalogue structure, not an internal-account concern.
        label: 'Categories',
        icon: 'fa-sitemap',
        route: '/categories',
        requiredPermission: 'category:read',
      },
      {
        label: 'Inventory',
        icon: 'fa-warehouse',
        route: '/inventory',
        requiredPermission: 'inventory:read',
      },
      {
        label: 'Customers',
        icon: 'fa-users',
        route: '/customers',
        requiredPermission: 'customer:read',
      },
    ],
  },
  /*
   * Administration — TASK-140, the first section added since TASK-137.
   *
   * SEPARATE FROM COMMERCE, because internal users are not a commerce entity
   * and sitting "Users" beside "Customers" is exactly the confusion the two
   * account domains exist to prevent. One is an employee who signs in to this
   * dashboard; the other is a shopper who never can.
   *
   * `user:read` is the real permission from V2__seed_roles_and_permissions.sql,
   * held by ADMIN alone among the seeded roles — so a CATALOG_MANAGER or
   * ORDER_MANAGER sees no Administration heading at all, since TASK-137's
   * sidenav drops a section whose every item is hidden.
   */
  {
    heading: 'Administration',
    items: [
      {
        label: 'Internal users',
        icon: 'fa-user-shield',
        route: '/users',
        requiredPermission: 'user:read',
      },
      {
        // TASK-141. `role:read` also gates the permission catalogue —
        // PermissionController reuses it, since there is no permission:read in
        // the seed and the catalogue is only useful to someone managing roles.
        label: 'Roles',
        icon: 'fa-user-tag',
        route: '/roles',
        requiredPermission: 'role:read',
      },
      {
        // TASK-145. `audit:read` is held by ADMIN alone among the seeded
        // roles, so this item is invisible to CATALOG_MANAGER and
        // ORDER_MANAGER.
        label: 'Audit log',
        icon: 'fa-clipboard-list',
        route: '/audit',
        requiredPermission: 'audit:read',
      },
    ],
  },
];
