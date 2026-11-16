import { Routes } from '@angular/router';
import { ShellLayout } from './layout/shell-layout';
import { ChangePasswordPage } from './pages/change-password-page';
import { LoginPage } from './pages/login-page';
import { PlaceholderPage } from './pages/placeholder-page';

/**
 * Two layouts, not one — TASK-138 restructuring TASK-137's flat list.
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
 * STILL NO ROUTE GUARDS, and now the absence is conspicuous: there is a login,
 * so nothing stops someone typing /orders and getting the shell with an empty
 * sidenav. TASK-139 is exactly that task — "implement a route guard checking
 * the permission a route declares" — and it has the /unauthorised page below to
 * send a refused user to. Guarding here would duplicate what it is about to
 * build, against a `requiredPermission` that nav.config.ts declares per nav
 * item rather than per route.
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
    children: [
      {
        path: '',
        component: PlaceholderPage,
        pathMatch: 'full',
        data: { title: 'Dashboard', plannedIn: 'TASK-139' },
      },
      {
        path: 'orders',
        component: PlaceholderPage,
        data: { title: 'Orders', plannedIn: 'TASK-140' },
      },
      {
        path: 'products',
        component: PlaceholderPage,
        data: { title: 'Products', plannedIn: 'TASK-141' },
      },
      {
        path: 'inventory',
        component: PlaceholderPage,
        data: { title: 'Inventory', plannedIn: 'TASK-142' },
      },
      {
        path: 'customers',
        component: PlaceholderPage,
        data: { title: 'Customers', plannedIn: 'TASK-143' },
      },
      {
        path: 'unauthorised',
        component: PlaceholderPage,
        data: { title: 'Not permitted', plannedIn: 'TASK-139' },
      },
      {
        path: '**',
        component: PlaceholderPage,
        data: { title: 'Page not found', plannedIn: 'A later Phase 13 task' },
      },
    ],
  },
];
