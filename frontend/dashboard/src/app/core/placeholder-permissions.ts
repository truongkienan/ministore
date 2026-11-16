import { APP_INITIALIZER, Provider, inject } from '@angular/core';
import { PermissionService } from './permission.service';

/* =============================================================================
   PLACEHOLDER — DELETE THIS ENTIRE FILE IN TASK-138.
   =============================================================================

   TASK-137 must render navigation from configuration and hide items the user
   may not use. TASK-138 is what signs a user in. So at this point in the plan
   there is no login, no token, and no permission set — and the task cannot
   demonstrate its own expected result without one.

   An empty set would hide EVERY item and leave the shell looking broken, so
   this grants a set by hand. That is a lie sitting in the code until TASK-138
   replaces it, and it is written to be found rather than to blend in:

     * one file, nothing else imports PLACEHOLDER_PERMISSIONS
     * named so `grep -ri placeholder frontend/dashboard/src` finds every piece
     * registered in app.config.ts on a single line marked with TASK-138

   WHAT TASK-138 DOES: delete this file, remove its provider from app.config.ts,
   and call PermissionService.grant() with the `perms` claim decoded from the
   internal token. PermissionService itself does not change — only where its
   set comes from.

   THE SET BELOW IS CATALOG_MANAGER'S, deliberately NOT ADMIN's. An admin holds
   every permission, so every nav item renders and the filtering looks like it
   works whether or not it does. CATALOG_MANAGER holds product, category and
   inventory reads but NOT `order:read` or `customer:read`, so two of the five
   items are hidden — which makes the mechanism visible the moment anyone opens
   the page, and makes a regression visible too.

   Strings copied from internal-identity-service's
   V2__seed_roles_and_permissions.sql, where CATALOG_MANAGER "Manages products,
   categories and stock".
   ============================================================================= */

export const PLACEHOLDER_PERMISSIONS: readonly string[] = [
  'product:read',
  'product:create',
  'product:update',
  'product:delete',
  'category:read',
  'category:create',
  'category:update',
  'category:delete',
  'inventory:read',
  'inventory:update',
];

/** PLACEHOLDER — removed from app.config.ts by TASK-138. */
export function providePlaceholderPermissions(): Provider {
  return {
    provide: APP_INITIALIZER,
    multi: true,
    useFactory: () => {
      const permissions = inject(PermissionService);
      return () => permissions.grant(PLACEHOLDER_PERMISSIONS);
    },
  };
}
