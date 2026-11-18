import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from './api.config';
import { Role } from './internal-users.service';

/** internal-identity-service's PermissionResponse. */
export interface Permission {
  readonly id: string;
  readonly resource: string;
  readonly action: string;

  /** `resource:action`, the exact string a token's `perms` claim carries. */
  readonly code: string;

  readonly description: string;
}

const ROLES = `${API_BASE_URL}/api/v1/internal/roles`;
const PERMISSIONS = `${API_BASE_URL}/api/v1/internal/permissions`;

/**
 * Role and permission management — TASK-141.
 *
 * `Role` IS REUSED FROM internal-users.service RATHER THAN REDECLARED. Both
 * files describe the same `RoleResponse`, and two copies of a wire shape drift:
 * the one place that remembered to add a field and the one that did not look
 * identical until something reads the missing one as undefined.
 *
 * THE PERMISSION CATALOGUE IS GUARDED BY `role:read`, NOT A `permission:read`.
 * There is no such permission in the seed — the 21 codes are product, category,
 * inventory, order, customer, role, user and audit — so PermissionController
 * reuses `role:read`, on the reasoning that the catalogue is only useful to
 * someone managing roles. Worth knowing because a page needing the catalogue
 * needs no extra permission.
 */
@Injectable({ providedIn: 'root' })
export class RolesService {
  private readonly http = inject(HttpClient);

  list(): Observable<Role[]> {
    return this.http.get<Role[]>(ROLES);
  }

  create(request: { name: string; description: string }): Observable<Role> {
    return this.http.post<Role>(ROLES, request);
  }

  /**
   * Renames or re-describes a role.
   *
   * A SYSTEM ROLE'S DESCRIPTION IS EDITABLE AND ITS NAME IS NOT, which is an
   * asymmetry worth stating because nothing else makes it visible:
   * `RoleService.update` refuses only when `renaming && role.isSystem()`. The
   * page does not expose that — an edit form that opens on ADMIN with an inert
   * name field and a live description field is more confusing than no form —
   * so system rows are read-only here by choice, not because the API insists.
   */
  update(id: string, request: { name: string; description: string }): Observable<Role> {
    return this.http.put<Role>(`${ROLES}/${id}`, request);
  }

  /**
   * Deletes a role. Refused twice over, and both refusals reach the user.
   *
   * `SYSTEM_ROLE_IMMUTABLE` for a seeded role, and `ROLE_IN_USE` with a count
   * when accounts still hold it — "N account(s) still hold this role." Both
   * arrive as 409 with the message, which is why the page shows the server's
   * text rather than its own.
   */
  delete(id: string): Observable<void> {
    return this.http.delete<void>(`${ROLES}/${id}`);
  }

  permissionsOf(id: string): Observable<Permission[]> {
    return this.http.get<Permission[]>(`${ROLES}/${id}/permissions`);
  }

  /**
   * Replaces a role's permission set wholesale.
   *
   * A FULL REPLACE taking `permissionIds`, same as TASK-140's role assignment,
   * so the panel must submit every permission the role should end up with.
   *
   * REFUSED OUTRIGHT FOR SYSTEM ROLES — `SYSTEM_ROLE_IMMUTABLE`, "A system
   * role's permissions cannot be changed." The service's own comment gives the
   * reason and it is a good one: "stripping role:update from ADMIN would leave
   * nobody able to put it back." Since all three seeded roles are system
   * roles, demonstrating this task's expected result requires creating a role
   * first.
   */
  setPermissions(id: string, permissionIds: readonly string[]): Observable<Permission[]> {
    return this.http.put<Permission[]>(`${ROLES}/${id}/permissions`, { permissionIds });
  }

  /** The whole catalogue — 21 permissions in the seed. */
  allPermissions(): Observable<Permission[]> {
    return this.http.get<Permission[]>(PERMISSIONS);
  }
}
