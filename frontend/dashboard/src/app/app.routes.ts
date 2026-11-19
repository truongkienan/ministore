import { Routes } from '@angular/router';
import { permissionGuard } from './core/permission.guard';
import { ShellLayout } from './layout/shell-layout';
import { ChangePasswordPage } from './pages/change-password-page';
import { LoginPage } from './pages/login-page';
import { PlaceholderPage } from './pages/placeholder-page';
import { AuditPage } from './pages/audit-page';
import { CategoriesPage } from './pages/categories-page';
import { InventoryPage } from './pages/inventory-page';
import { OrdersPage } from './pages/orders-page';
import { ProductsPage } from './pages/products-page';
import { RolesPage } from './pages/roles-page';
import { UsersPage } from './pages/users-page';
import { UnauthorisedPage } from './pages/unauthorised-page';

/**
 * Two layouts, not one — TASK-138 restructuring TASK-137's flat list, now
 * guarded by TASK-139.
 *
 * /login and /change-password render the template's #layoutAuthentication: a
 * centred card on a coloured background, no sidenav, no topnav. Everything else
 * is a child of ShellLayout, which holds the SB Admin shell TASK-137 built.
 * The template drew this line itself — login.html and index.html use different
 * wrappers with different styles — and a sign-in screen framed by navigation
 * the user has not yet earned would have been absurd.
 *
 * ORDER MATTERS AND IS LOAD-BEARING. ShellLayout's path is '' with no
 * pathMatch, which prefix-matches every URL, so it would swallow /login if it
 * came first. The two authentication routes are therefore declared above it.
 *
 * THE GUARD IS ON THE PARENT, ONCE, NOT ON EACH CHILD — TASK-139. Angular runs
 * a parent's canActivate before resolving its children, so one declaration
 * covers every route in the shell including ones added later. Per-child guards
 * would be the version where TASK-140 adds a page, forgets the guard, and the
 * page is simply open: the same drift nav.config.ts avoids by making
 * requiredPermission a required field.
 *
 * EVERY DASHBOARD ROUTE NOW DECLARES THE PERMISSION IT NEEDS, and the strings
 * duplicate what nav.config.ts says per nav item. That duplication is
 * deliberate and tested: deriving the guard's permission from NAV_SECTIONS
 * would leave /unauthorised, the wildcard, and every future detail route
 * (/orders/:id) with no nav item and therefore no permission — and each of
 * those exceptions is a door. permission-consistency.spec.ts fails if the two
 * files ever disagree, which is the same shape as TopicDeclarationTest and
 * ChangeLogVersionTest in `common`.
 *
 * /unauthorised AND THE WILDCARD DECLARE NO PERMISSION, deliberately. A user
 * refused everything must still be able to read the page explaining why —
 * otherwise the 403 page redirects to itself — and a signed-in user who
 * mistypes a URL should get the dashboard's 404 rather than a lecture. Both
 * still require a session, so a signed-out visitor gets /login instead.
 *
 * The dashboard components are still PLACEHOLDERS; TASK-140 onwards replace
 * them. The wildcard maps to TASK-134's 404.html mapping, and sits inside the
 * shell because a wrong URL from a signed-in user should still have navigation
 * to get out with.
 */
export const routes: Routes = [
  {
    path: 'login',
    component: LoginPage,
  },
  {
    path: 'change-password',
    component: ChangePasswordPage,
  },
  {
    path: '',
    component: ShellLayout,
    canActivate: [permissionGuard],
    children: [
      /*
       * plannedIn CORRECTED HERE — TASK-139. TASK-137 filled these in
       * sequentially (139, 140, 141, 142, 143) and the sequence was wrong:
       * TASK-140 is INTERNAL user management, not storefront customers, and
       * TASK-141 is roles, not products. Checked against task_list.md rather
       * than assumed, which is how the error was found.
       *
       * TWO OF THESE PAGES HAVE NO OWNING TASK, and saying so beats naming a
       * plausible number. TASK-134's mapping sends index.html to `/` and
       * tables.html to four routes including /customers, but Phase 13's
       * remaining tasks are internal users (140), roles (141), catalog (142),
       * inventory (143), orders (144), audit (145) and build config (146).
       * Nothing builds the dashboard home, and nothing builds a customer list.
       * Recorded in the Change Log as a gap for the backlog.
       */
      {
        path: '',
        component: PlaceholderPage,
        pathMatch: 'full',
        data: { title: 'Dashboard', plannedIn: 'no Phase 13 task yet', requiredPermission: 'order:read' },
      },
      {
        // TASK-144 replaced the placeholder TASK-137 put here.
        path: 'orders',
        component: OrdersPage,
        data: { title: 'Orders', requiredPermission: 'order:read' },
      },
      {
        // TASK-142 replaced the placeholder TASK-137 put here.
        path: 'products',
        component: ProductsPage,
        data: { title: 'Products', requiredPermission: 'product:read' },
      },
      {
        // TASK-142. Must match nav.config.ts's "Categories" item.
        path: 'categories',
        component: CategoriesPage,
        data: { title: 'Categories', requiredPermission: 'category:read' },
      },
      {
        // TASK-143 replaced the placeholder TASK-137 put here.
        path: 'inventory',
        component: InventoryPage,
        data: { title: 'Inventory', requiredPermission: 'inventory:read' },
      },
      {
        path: 'customers',
        component: PlaceholderPage,
        data: { title: 'Customers', plannedIn: 'no Phase 13 task yet', requiredPermission: 'customer:read' },
      },
      {
        // TASK-140, the first route here that is a real page rather than a
        // placeholder. Its permission must match nav.config.ts's "Internal
        // users" item, which permission-consistency.spec.ts enforces.
        path: 'users',
        component: UsersPage,
        data: { title: 'Internal users', requiredPermission: 'user:read' },
      },
      {
        // TASK-145. Must match nav.config.ts's "Audit log" item.
        path: 'audit',
        component: AuditPage,
        data: { title: 'Audit log', requiredPermission: 'audit:read' },
      },
      {
        // TASK-141. Must match nav.config.ts's "Roles" item.
        path: 'roles',
        component: RolesPage,
        data: { title: 'Roles and permissions', requiredPermission: 'role:read' },
      },
      {
        // No requiredPermission: a user refused everything must be able to
        // read this. See the guard — a session is still required.
        path: 'unauthorised',
        component: UnauthorisedPage,
      },
      {
        path: '**',
        component: PlaceholderPage,
        data: { title: 'Page not found', plannedIn: 'A later Phase 13 task' },
      },
    ],
  },
];
