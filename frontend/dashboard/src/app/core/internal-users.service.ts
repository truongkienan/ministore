import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from './api.config';

/** internal-identity-service's InternalUserStatus. Mirrors ck_internal_users_status. */
export type InternalUserStatus = 'ACTIVE' | 'SUSPENDED' | 'DISABLED';

/** internal-identity-service's InternalUserResponse, as it arrives. */
export interface InternalUser {
  readonly id: string;
  readonly username: string;
  readonly email: string;
  readonly fullName: string;
  readonly status: InternalUserStatus;
  readonly mustChangePassword: boolean;
  readonly lockedUntil: string | null;
  readonly lastLoginAt: string | null;
  readonly createdAt: string;
  readonly updatedAt: string;
}

/** internal-identity-service's RoleResponse. */
export interface Role {
  readonly id: string;
  readonly name: string;
  readonly description: string;
  readonly system: boolean;
}

export interface CreateInternalUser {
  readonly username: string;
  readonly email: string;
  readonly fullName: string;
  readonly password: string;
}

const USERS = `${API_BASE_URL}/api/v1/internal/users`;
const ROLES = `${API_BASE_URL}/api/v1/internal/roles`;

/**
 * Internal account management — TASK-140.
 *
 * A THIN WRAPPER, ON PURPOSE. Every method is one call to one endpoint that
 * already exists; TASK-045 built all of them and TASK-046 put `@PreAuthorize`
 * on each. Nothing here decides anything, so there is nothing here to get
 * wrong independently of the server.
 *
 * NO Authorization HEADER IS SET: authInterceptor attaches the session token
 * to every request going to the gateway. Setting it here as well would be the
 * seventh place that has to remember.
 *
 * THERE IS NO delete(), AND THAT IS NOT AN OMISSION. The permission table has
 * `user:read`, `user:create` and `user:update` and no `user:delete`, and the
 * controller exposes no DELETE mapping. Deactivation is a status change —
 * which is the right design for accounts that appear in audit records, since
 * deleting one would orphan every entry naming it.
 */
@Injectable({ providedIn: 'root' })
export class InternalUsersService {
  private readonly http = inject(HttpClient);

  /**
   * Every internal account.
   *
   * UNPAGED, because the endpoint is: it returns a plain
   * `List<InternalUserResponse>` with no page, size, sort or search parameter.
   * DataTable sorts and pages the array client-side for that reason. Fine for
   * a staff directory; the day this needs a server page, the endpoint changes
   * first.
   */
  list(): Observable<InternalUser[]> {
    return this.http.get<InternalUser[]>(USERS);
  }

  get(id: string): Observable<InternalUser> {
    return this.http.get<InternalUser>(`${USERS}/${id}`);
  }

  /**
   * Creates an account. The server forces a password change on first login.
   *
   * `InternalUser`'s administrator constructor sets `must_change_password =
   * true` unconditionally — "the administrator necessarily knows the initial
   * password, and the owner must replace it before any dashboard token is
   * issued." So the password sent here lives exactly until the new user signs
   * in once, and the creating admin has to pass it on out of band.
   */
  create(request: CreateInternalUser): Observable<InternalUser> {
    return this.http.post<InternalUser>(USERS, request);
  }

  /**
   * Updates the two fields the server accepts.
   *
   * NOT username, which is immutable, and NOT password, which only the owner
   * may change through /api/v1/auth/internal/password. UpdateInternalUserRequest
   * is exactly `{email, fullName}`, so sending more would be silently dropped.
   */
  update(id: string, request: { email: string; fullName: string }): Observable<InternalUser> {
    return this.http.put<InternalUser>(`${USERS}/${id}`, request);
  }

  changeStatus(id: string, status: InternalUserStatus): Observable<InternalUser> {
    return this.http.put<InternalUser>(`${USERS}/${id}/status`, { status });
  }

  rolesOf(id: string): Observable<Role[]> {
    return this.http.get<Role[]>(`${USERS}/${id}/roles`);
  }

  /**
   * Replaces an account's roles wholesale.
   *
   * A FULL REPLACE, not add/remove — `UpdateUserRolesRequest` carries a
   * complete `List<UUID> roleIds`. So the UI must submit every role the user
   * should end up with, and sending only the newly-ticked one would silently
   * remove the rest.
   */
  setRoles(id: string, roleIds: readonly string[]): Observable<Role[]> {
    return this.http.put<Role[]>(`${USERS}/${id}/roles`, { roleIds });
  }

  /** Every role that exists, for the assignment checkboxes. */
  allRoles(): Observable<Role[]> {
    return this.http.get<Role[]>(ROLES);
  }
}
