import { Injectable, computed, signal } from '@angular/core';

/**
 * What the signed-in internal user is allowed to do — TASK-137.
 *
 * Holds the flattened `resource:action` set that arrives as the internal
 * token's `perms` claim, and answers the one question the navigation asks:
 * may this user see this item?
 *
 * A SIGNAL rather than an observable, because the permission set changes
 * exactly twice in a session — at sign-in and at sign-out — and every consumer
 * is a template asking a synchronous question. Angular's templates read signals
 * directly, so the sidenav re-filters itself on sign-in with no subscription to
 * manage and nothing to unsubscribe.
 *
 * THIS IS NOT A SECURITY BOUNDARY, and the distinction matters enough to state
 * where someone will read it. Hiding a nav item stops a user being shown a page
 * they cannot use; it does not stop them reaching it. The token is in the
 * browser and so is this code, so both are the user's to edit. Every endpoint
 * behind these routes checks the same permission server-side, independently —
 * docs/authentication.md: "Each service [validates] the specific permission the
 * endpoint requires." That check is the boundary. This one is courtesy.
 *
 * TASK-138 REPLACED THE SOURCE, NOT THIS CLASS, which is what TASK-137
 * predicted and is recorded here because the prediction held: not a line of
 * this file changed. AuthService now calls `grant()` with the `perms` claim it
 * decodes from a real internal token and `revoke()` on sign-out, and
 * placeholder-permissions.ts — the hard-coded set that stood in until there was
 * a login — is deleted.
 */
@Injectable({ providedIn: 'root' })
export class PermissionService {
  private readonly granted = signal<ReadonlySet<string>>(new Set());

  /**
   * True once a permission set has been loaded at all.
   *
   * Distinguishes "signed out" from "signed in with no permissions", which
   * otherwise look identical to the navigation: both render nothing. TASK-138
   * uses it to decide between showing the login page and showing an empty
   * dashboard.
   */
  readonly isLoaded = computed(() => this.granted().size > 0);

  /** Every permission currently held, for diagnostics and tests. */
  readonly all = computed(() => [...this.granted()].sort());

  /**
   * Whether the user holds this exact `resource:action`.
   *
   * EXACT MATCH, no wildcards and no implication. It is tempting to let
   * `product:update` imply `product:read`, and the server does not do that —
   * the permissions table lists them separately and a role may hold either.
   * Inventing an implication here would show a nav item the server then refuses,
   * which is worse than hiding one the user could have used.
   */
  has(permission: string): boolean {
    return this.granted().has(permission);
  }

  /** Called at sign-in with the token's `perms` claim. */
  grant(permissions: readonly string[]): void {
    this.granted.set(new Set(permissions));
  }

  /** Called at sign-out. */
  revoke(): void {
    this.granted.set(new Set());
  }
}
