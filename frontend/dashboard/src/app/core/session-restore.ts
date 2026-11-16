import { EnvironmentProviders, inject, provideAppInitializer } from '@angular/core';
import { AuthService } from './auth.service';

/**
 * Re-establishes permissions from sessionStorage before the first render —
 * TASK-138, and this file replaces placeholder-permissions.ts.
 *
 * TASK-137 wrote that placeholder to be deleted, and this is the deletion: the
 * permission set no longer comes from a hard-coded array but from the `perms`
 * claim of a real token. PermissionService itself did not change, exactly as
 * TASK-137 predicted — only where its set comes from.
 *
 * WHY AN INITIALIZER RATHER THAN A SERVICE CONSTRUCTOR: the token survives a
 * page refresh in sessionStorage, but PermissionService holds its set in
 * memory. Without restoring it before the first render, F5 would leave a user
 * holding a valid token and looking at a dashboard with no navigation — signed
 * in, apparently broken, nothing thrown. Putting the restore in AuthService's
 * constructor would be worse than it looks: a root service is created lazily on
 * first injection, so whether it ran at all would depend on whether some other
 * component happened to need it.
 *
 * provideAppInitializer, NOT APP_INITIALIZER. The token the placeholder used is
 * deprecated as of Angular v19 in favour of this function, which takes the
 * callback directly instead of a multi-provider with a useFactory.
 */
export function provideSessionRestore(): EnvironmentProviders {
  return provideAppInitializer(() => {
    inject(AuthService).restore();
  });
}
