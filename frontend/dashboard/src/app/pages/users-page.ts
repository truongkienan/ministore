import { Component, OnInit, TemplateRef, computed, inject, signal, viewChild } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Breadcrumb } from '../layout/breadcrumb';
import { AuthService } from '../core/auth.service';
import { HasPermission } from '../core/has-permission.directive';
import {
  InternalUser,
  InternalUserStatus,
  InternalUsersService,
  Role,
} from '../core/internal-users.service';
import { RECOMMENDED_MIN_LENGTH } from './change-password-page';
import { ColumnDef, DataTable } from '../shared/data-table';

/** Which panel is open, if any. Only one at a time. */
type Panel =
  | { readonly kind: 'none' }
  | { readonly kind: 'create' }
  | { readonly kind: 'edit'; readonly user: InternalUser }
  | { readonly kind: 'roles'; readonly user: InternalUser };

/**
 * Internal account management — TASK-140.
 *
 * "Internal accounts are fully manageable from the dashboard": listing,
 * creation, editing, activation, deactivation and role assignment. Six
 * endpoints, all built by TASK-045 and all `@PreAuthorize`d by TASK-046.
 *
 * NO DELETE, and the page says so rather than hiding it. There is no
 * `user:delete` permission and no DELETE mapping — accounts are deactivated
 * instead, which is correct for rows that audit records point at.
 *
 * TWO DEACTIVATED STATES EXIST AND THE UI OFFERS ONE. The enum is ACTIVE,
 * SUSPENDED, DISABLED; the task names two actions. Nothing in the docs
 * distinguishes suspended from disabled and `InternalLoginService` refuses
 * both identically — `isLocked() || !isActive()` — so this sets SUSPENDED and
 * leaves DISABLED to mean whatever a later task decides, displaying it where
 * it already exists. Inventing a difference here would make it permanent.
 *
 * ACTIONS ARE WRAPPED IN *appHasPermission, which is TASK-139's directive
 * getting its first real caller. Reading the list needs `user:read`, which
 * the route guard has already checked; creating and editing need
 * `user:create` and `user:update`, which it has not. A SUPPORT_AGENT holding
 * only `user:read` should see the directory and no buttons — rather than
 * buttons that 403.
 */
@Component({
  selector: 'app-users-page',
  imports: [Breadcrumb, DataTable, HasPermission, ReactiveFormsModule],
  templateUrl: './users-page.html',
})
export class UsersPage implements OnInit {
  private readonly users = inject(InternalUsersService);
  private readonly auth = inject(AuthService);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly rows = signal<readonly InternalUser[]>([]);
  protected readonly roles = signal<readonly Role[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly panel = signal<Panel>({ kind: 'none' });

  /** The roles ticked in the assignment panel, by id. */
  protected readonly selectedRoleIds = signal<ReadonlySet<string>>(new Set());

  protected readonly minLength = RECOMMENDED_MIN_LENGTH;

  /** Cell templates, declared in the view and handed to the table. */
  private readonly statusCell = viewChild.required<TemplateRef<{ $implicit: InternalUser }>>('statusCell');
  private readonly rolesCell = viewChild.required<TemplateRef<{ $implicit: InternalUser }>>('rolesCell');
  private readonly actionsCell = viewChild.required<TemplateRef<{ $implicit: InternalUser }>>('actionsCell');

  /** Role names per user id, filled lazily so the list is one request. */
  protected readonly rolesByUser = signal<ReadonlyMap<string, readonly string[]>>(new Map());

  protected readonly createForm = this.formBuilder.nonNullable.group({
    // The server's own pattern, from CreateInternalUserRequest. Enforcing it
    // here turns a 400 into an inline message, without replacing the check.
    username: ['', [Validators.required, Validators.pattern(/^[a-z][a-z0-9._-]*$/), Validators.maxLength(50)]],
    email: ['', [Validators.required, Validators.email, Validators.maxLength(255)]],
    fullName: ['', [Validators.required, Validators.maxLength(150)]],
    password: ['', [Validators.required, Validators.minLength(RECOMMENDED_MIN_LENGTH)]],
  });

  protected readonly editForm = this.formBuilder.nonNullable.group({
    email: ['', [Validators.required, Validators.email, Validators.maxLength(255)]],
    fullName: ['', [Validators.required, Validators.maxLength(150)]],
  });

  protected readonly columns = computed<readonly ColumnDef<InternalUser>[]>(() => [
    { header: 'Username', value: (user) => user.username },
    { header: 'Full name', value: (user) => user.fullName },
    { header: 'Email', value: (user) => user.email },
    {
      header: 'Status',
      // The status word still drives sort and search even though the cell
      // renders a badge — which is what makes typing "suspended" work.
      value: (user) => user.status,
      template: this.statusCell(),
    },
    {
      header: 'Roles',
      value: (user) => (this.rolesByUser().get(user.id) ?? []).join(', '),
      template: this.rolesCell(),
    },
    {
      header: 'Last login',
      value: (user) => user.lastLoginAt ?? 'never',
    },
    {
      header: '',
      value: () => '',
      sortable: false,
      cellClass: 'text-right',
      template: this.actionsCell(),
    },
  ]);

  ngOnInit(): void {
    this.reload();
    this.users.allRoles().subscribe({
      next: (roles) => this.roles.set(roles),
      // A failed role list must not blank the page: the directory is still
      // useful without it, and only the assignment panel degrades.
      error: () => this.roles.set([]),
    });
  }

  protected reload(): void {
    this.loading.set(true);
    this.error.set(null);

    this.users.list().subscribe({
      next: (users) => {
        this.rows.set(users);
        this.loading.set(false);
        this.loadRoles(users);
      },
      error: (error: unknown) => {
        this.error.set(messageFrom(error));
        this.loading.set(false);
      },
    });
  }

  /**
   * Fetches each user's roles.
   *
   * N+1 BY NECESSITY, AND BOUNDED BY A STAFF DIRECTORY. There is no endpoint
   * returning users with their roles — InternalUserResponse carries no roles
   * field, and `/users/{id}/roles` is per user. For tens of internal accounts
   * that is tens of small requests; it would be the wrong shape for thousands,
   * and the fix then is a server-side join rather than cleverness here.
   */
  private loadRoles(users: readonly InternalUser[]): void {
    for (const user of users) {
      this.users.rolesOf(user.id).subscribe({
        next: (roles) =>
          this.rolesByUser.update((map) => new Map(map).set(user.id, roles.map((role) => role.name))),
        error: () => undefined,
      });
    }
  }

  // ---- panels -------------------------------------------------------------

  protected openCreate(): void {
    this.createForm.reset();
    this.notice.set(null);
    this.panel.set({ kind: 'create' });
  }

  protected openEdit(user: InternalUser): void {
    this.editForm.setValue({ email: user.email, fullName: user.fullName });
    this.notice.set(null);
    this.panel.set({ kind: 'edit', user });
  }

  protected openRoles(user: InternalUser): void {
    this.notice.set(null);
    this.panel.set({ kind: 'roles', user });

    // Read the current roles fresh rather than trusting the list's cache: the
    // panel is about to replace them wholesale, and submitting a stale set
    // would silently revoke whatever changed in between.
    this.users.rolesOf(user.id).subscribe({
      next: (roles) => this.selectedRoleIds.set(new Set(roles.map((role) => role.id))),
      error: (error: unknown) => this.error.set(messageFrom(error)),
    });
  }

  protected closePanel(): void {
    this.panel.set({ kind: 'none' });
  }

  protected toggleRole(roleId: string): void {
    this.selectedRoleIds.update((selected) => {
      const next = new Set(selected);
      if (next.has(roleId)) {
        next.delete(roleId);
      } else {
        next.add(roleId);
      }
      return next;
    });
  }

  protected isRoleSelected(roleId: string): boolean {
    return this.selectedRoleIds().has(roleId);
  }

  // ---- actions ------------------------------------------------------------

  protected submitCreate(): void {
    if (this.createForm.invalid || this.busy()) {
      this.createForm.markAllAsTouched();
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.users.create(this.createForm.getRawValue()).subscribe({
      next: (created) => {
        this.busy.set(false);
        this.closePanel();
        this.notice.set(
          `Created ${created.username}. They must change this password at their first sign-in.`,
        );
        this.reload();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  protected submitEdit(user: InternalUser): void {
    if (this.editForm.invalid || this.busy()) {
      this.editForm.markAllAsTouched();
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.users.update(user.id, this.editForm.getRawValue()).subscribe({
      next: () => {
        this.busy.set(false);
        this.closePanel();
        this.notice.set(`Updated ${user.username}.`);
        this.reload();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  protected submitRoles(user: InternalUser): void {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.users.setRoles(user.id, [...this.selectedRoleIds()]).subscribe({
      next: (roles) => {
        this.busy.set(false);
        this.rolesByUser.update((map) =>
          new Map(map).set(user.id, roles.map((role) => role.name)),
        );
        this.closePanel();
        this.notice.set(`Updated roles for ${user.username}.`);
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  protected setStatus(user: InternalUser, status: InternalUserStatus): void {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.users.changeStatus(user.id, status).subscribe({
      next: () => {
        this.busy.set(false);
        this.notice.set(
          status === 'ACTIVE' ? `Activated ${user.username}.` : `Suspended ${user.username}.`,
        );
        this.reload();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  /**
   * Whether this row is the signed-in administrator.
   *
   * NOTHING SERVER-SIDE STOPS AN ADMIN SUSPENDING THEMSELVES, and the result
   * is losing the dashboard mid-session with no way back in unless someone
   * else holds `user:update`. On a system whose only seeded administrator is
   * the bootstrap account, that can mean nobody. The button is therefore
   * disabled for your own row — a guard rail, not a permission: the API would
   * accept the call, which is worth knowing if this ever needs doing
   * deliberately.
   */
  protected isSelf(user: InternalUser): boolean {
    return this.auth.username() === user.username;
  }

  protected badgeClass(status: InternalUserStatus): string {
    switch (status) {
      case 'ACTIVE':
        return 'badge badge-success';
      case 'SUSPENDED':
        return 'badge badge-warning';
      case 'DISABLED':
        return 'badge badge-secondary';
    }
  }
}

/** The server's message where there is one, as elsewhere in the dashboard. */
function messageFrom(error: unknown): string {
  const body = (error as { error?: { message?: unknown } } | null)?.error;

  if (body !== undefined && body !== null && typeof body.message === 'string') {
    return body.message;
  }

  const status = (error as { status?: unknown } | null)?.status;

  if (status === 403) {
    return 'Your account does not hold the permission for that.';
  }

  return status === 0
    ? 'Could not reach the server. Check that the API gateway is running.'
    : 'That did not work. Try again.';
}
