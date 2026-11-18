import { Component, OnInit, TemplateRef, computed, inject, signal, viewChild } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Breadcrumb } from '../layout/breadcrumb';
import { HasPermission } from '../core/has-permission.directive';
import { Role } from '../core/internal-users.service';
import { Permission, RolesService } from '../core/roles.service';
import { ColumnDef, DataTable } from '../shared/data-table';

type Panel =
  | { readonly kind: 'none' }
  | { readonly kind: 'create' }
  | { readonly kind: 'edit'; readonly role: Role }
  | { readonly kind: 'permissions'; readonly role: Role };

/** The catalogue grouped for display, since 21 flat checkboxes read as noise. */
interface PermissionGroup {
  readonly resource: string;
  readonly permissions: readonly Permission[];
}

/**
 * Role and permission management — TASK-141.
 *
 * THE EXPECTED RESULT IS "changing a role's permissions immediately changes
 * what its members can do", AND TWO THINGS HAD TO BE UNDERSTOOD BEFORE IT
 * COULD BE BUILT.
 *
 * FIRST: IT CANNOT BE DEMONSTRATED ON THE SEEDED DATA AT ALL. `setPermissions`
 * refuses system roles — `SYSTEM_ROLE_IMMUTABLE` — and ADMIN, CATALOG_MANAGER
 * and ORDER_MANAGER are all `is_system = TRUE`. The service's reason is sound:
 * "stripping role:update from ADMIN would leave nobody able to put it back."
 * New roles are always non-system — `Role`'s constructor says "only a
 * migration may create a system role" — so the create path is a precondition
 * of the expected result rather than a convenience.
 *
 * SECOND: "IMMEDIATELY" MEANS ON THE NEXT TOKEN REFRESH, and that is a real
 * mechanism rather than a hedge. `InternalTokenRefreshService` calls
 * findRoleNames and findPermissionCodes against the database on every refresh
 * instead of copying the old claims. TASK-138 stored the refresh token and
 * never used it, so this task wired it up too — without that, a permission
 * change reached a member only when their 15-minute access token expired and
 * the interceptor signed them out.
 *
 * SYSTEM ROLES ARE VISIBLE AND READ-ONLY, which is a choice rather than the
 * API's insistence: the server refuses renaming and permission changes but
 * ALLOWS a description edit. Exposing that would mean an edit form that opens
 * on ADMIN with a dead name field, which is worse than no form. Listing them
 * matters because "what does CATALOG_MANAGER actually grant?" is most of why
 * anyone opens this page.
 *
 * THE SYSTEM CHECK IS PER-ROW, NOT *appHasPermission. An ADMIN holds
 * `role:update` and still cannot edit ADMIN, so the permission directive is
 * the wrong tool — it is used here only for the controls that genuinely depend
 * on a permission.
 */
@Component({
  selector: 'app-roles-page',
  imports: [Breadcrumb, DataTable, HasPermission, ReactiveFormsModule],
  templateUrl: './roles-page.html',
})
export class RolesPage implements OnInit {
  private readonly roles = inject(RolesService);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly rows = signal<readonly Role[]>([]);
  protected readonly catalogue = signal<readonly Permission[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly panel = signal<Panel>({ kind: 'none' });

  /** Ticked permissions in the assignment panel, by id. */
  protected readonly selectedPermissionIds = signal<ReadonlySet<string>>(new Set());

  /** Permission codes per role id, so the list can show a count. */
  protected readonly codesByRole = signal<ReadonlyMap<string, readonly string[]>>(new Map());

  private readonly systemCell = viewChild.required<TemplateRef<{ $implicit: Role }>>('systemCell');
  private readonly permsCell = viewChild.required<TemplateRef<{ $implicit: Role }>>('permsCell');
  private readonly actionsCell = viewChild.required<TemplateRef<{ $implicit: Role }>>('actionsCell');

  /**
   * The catalogue grouped by resource.
   *
   * Twenty-one checkboxes in one column is a wall; eight groups of two or four
   * is a form someone can reason about. Grouped on `resource` because that is
   * the axis the seed itself uses.
   */
  protected readonly groups = computed<readonly PermissionGroup[]>(() => {
    const byResource = new Map<string, Permission[]>();

    for (const permission of this.catalogue()) {
      const existing = byResource.get(permission.resource);
      if (existing === undefined) {
        byResource.set(permission.resource, [permission]);
      } else {
        existing.push(permission);
      }
    }

    return [...byResource.entries()]
      .map(([resource, permissions]) => ({ resource, permissions }))
      .sort((left, right) => left.resource.localeCompare(right.resource));
  });

  protected readonly createForm = this.formBuilder.nonNullable.group({
    // The server's own pattern, from CreateRoleRequest.
    name: ['', [Validators.required, Validators.pattern(/^[A-Z][A-Z0-9_]*$/), Validators.maxLength(50)]],
    description: ['', Validators.maxLength(255)],
  });

  protected readonly editForm = this.formBuilder.nonNullable.group({
    name: ['', [Validators.required, Validators.pattern(/^[A-Z][A-Z0-9_]*$/), Validators.maxLength(50)]],
    description: ['', Validators.maxLength(255)],
  });

  protected readonly columns = computed<readonly ColumnDef<Role>[]>(() => [
    { header: 'Role', value: (role) => role.name },
    { header: 'Description', value: (role) => role.description ?? '' },
    {
      header: 'Kind',
      // "system" / "custom" drives sort and search, so typing either filters.
      value: (role) => (role.system ? 'system' : 'custom'),
      template: this.systemCell(),
    },
    {
      header: 'Permissions',
      value: (role) => String((this.codesByRole().get(role.id) ?? []).length),
      template: this.permsCell(),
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

    this.roles.allPermissions().subscribe({
      next: (permissions) => this.catalogue.set(permissions),
      // The list is still useful without the catalogue; only the assignment
      // panel degrades, and it says so there rather than blanking the page.
      error: () => this.catalogue.set([]),
    });
  }

  protected reload(): void {
    this.loading.set(true);
    this.error.set(null);

    this.roles.list().subscribe({
      next: (roles) => {
        this.rows.set(roles);
        this.loading.set(false);
        this.loadPermissionCodes(roles);
      },
      error: (error: unknown) => {
        this.error.set(messageFrom(error));
        this.loading.set(false);
      },
    });
  }

  /**
   * One request per role for its permissions.
   *
   * N+1, SAME AS TASK-140's role loading, and bounded the same way: `RoleResponse`
   * carries no permissions field and the endpoint is per role. Four roles means
   * four small requests. The fix if this ever grows is a server-side join.
   */
  private loadPermissionCodes(roles: readonly Role[]): void {
    for (const role of roles) {
      this.roles.permissionsOf(role.id).subscribe({
        next: (permissions) =>
          this.codesByRole.update((map) =>
            new Map(map).set(role.id, permissions.map((permission) => permission.code)),
          ),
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

  protected openEdit(role: Role): void {
    this.editForm.setValue({ name: role.name, description: role.description ?? '' });
    this.notice.set(null);
    this.panel.set({ kind: 'edit', role });
  }

  protected openPermissions(role: Role): void {
    this.notice.set(null);
    this.panel.set({ kind: 'permissions', role });

    // Read fresh rather than trusting the list's cache: the panel replaces the
    // set wholesale, so a stale starting point would silently revoke whatever
    // changed in between.
    this.roles.permissionsOf(role.id).subscribe({
      next: (permissions) =>
        this.selectedPermissionIds.set(new Set(permissions.map((permission) => permission.id))),
      error: (error: unknown) => this.error.set(messageFrom(error)),
    });
  }

  protected closePanel(): void {
    this.panel.set({ kind: 'none' });
  }

  protected togglePermission(id: string): void {
    this.selectedPermissionIds.update((selected) => {
      const next = new Set(selected);
      if (next.has(id)) {
        next.delete(id);
      } else {
        next.add(id);
      }
      return next;
    });
  }

  protected isPermissionSelected(id: string): boolean {
    return this.selectedPermissionIds().has(id);
  }

  protected codesFor(role: Role): readonly string[] {
    return this.codesByRole().get(role.id) ?? [];
  }

  // ---- actions ------------------------------------------------------------

  protected submitCreate(): void {
    if (this.createForm.invalid || this.busy()) {
      this.createForm.markAllAsTouched();
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.roles.create(this.createForm.getRawValue()).subscribe({
      next: (created) => {
        this.busy.set(false);
        this.closePanel();
        this.notice.set(`Created ${created.name}. It holds no permissions yet.`);
        this.reload();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  protected submitEdit(role: Role): void {
    if (this.editForm.invalid || this.busy()) {
      this.editForm.markAllAsTouched();
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.roles.update(role.id, this.editForm.getRawValue()).subscribe({
      next: (updated) => {
        this.busy.set(false);
        this.closePanel();
        this.notice.set(`Updated ${updated.name}.`);
        this.reload();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  protected submitPermissions(role: Role): void {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.roles.setPermissions(role.id, [...this.selectedPermissionIds()]).subscribe({
      next: (permissions) => {
        this.busy.set(false);
        this.codesByRole.update((map) =>
          new Map(map).set(role.id, permissions.map((permission) => permission.code)),
        );
        this.closePanel();
        // Says where the change lands, because "immediately" is true by a
        // mechanism the user cannot see: the member's token is reissued on its
        // next refresh, re-reading permissions from the database.
        this.notice.set(
          `${role.name} now holds ${permissions.length} permission(s). ` +
            'Members pick this up when their session next refreshes.',
        );
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  protected confirmDelete(role: Role): void {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.roles.delete(role.id).subscribe({
      next: () => {
        this.busy.set(false);
        this.notice.set(`Deleted ${role.name}.`);
        this.reload();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        // ROLE_IN_USE arrives with its count — "N account(s) still hold this
        // role." — so the server's own text is more useful than ours.
        this.error.set(messageFrom(error));
      },
    });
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
