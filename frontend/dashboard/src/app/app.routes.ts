import { Routes } from '@angular/router';
import { PlaceholderPage } from './pages/placeholder-page';

/**
 * The seven routes TASK-134's page-to-route mapping identified — TASK-137.
 *
 * Every component is a PLACEHOLDER; TASK-139 onwards replace them. They exist
 * now because the navigation cannot be shown to work without somewhere to
 * navigate: routerLinkActive needs a matching route before it can apply the
 * template's `.active` styling, and a link to a route that does not exist
 * silently does nothing.
 *
 * NO ROUTE GUARDS YET, deliberately, and this is worth stating because their
 * absence looks like an oversight next to a nav that filters on permissions.
 * A guard needs somewhere to send a refused user — the /unauthorised page
 * TASK-134 mapped from 401.html — and it needs a signed-in user to refuse,
 * which TASK-138 provides. Hiding a nav item was never the boundary anyway:
 * every endpoint behind these routes checks its own permission server-side.
 *
 * The wildcard maps to TASK-134's 404.html mapping.
 */
export const routes: Routes = [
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
    data: { title: 'Not permitted', plannedIn: 'TASK-138' },
  },
  {
    path: '**',
    component: PlaceholderPage,
    data: { title: 'Page not found', plannedIn: 'A later Phase 13 task' },
  },
];
