import { Component, OnInit, TemplateRef, computed, inject, signal, viewChild } from '@angular/core';
import { FormBuilder, ReactiveFormsModule } from '@angular/forms';
import { Breadcrumb } from '../layout/breadcrumb';
import { AuditEntry, AuditService } from '../core/audit.service';
import { ColumnDef, DataTable } from '../shared/data-table';

/**
 * The audit log viewer — TASK-145.
 *
 * READ-ONLY, AND THAT IS THE POINT RATHER THAN A LIMITATION. The controller's
 * own comment says it: "a trail an administrator can edit is not an audit
 * trail." So there is no create, no edit, no delete and no bulk action — the
 * page's entire job is to let someone find an entry and read it.
 *
 * `audit:read` IS HELD BY ADMIN ALONE among the seeded roles, so the nav item
 * is invisible to CATALOG_MANAGER and ORDER_MANAGER, and TASK-137's sidenav
 * drops the whole Administration section for them if they hold nothing else in
 * it.
 *
 * SERVER-SIDE SEARCH, as on the orders page: the log grows without bound, so
 * `DataTable`'s own filter is switched off and the four parameters the endpoint
 * takes do the work. The task's words are "filters by actor, action, target,
 * and date range", and the target filter is what TASK-145's first half added —
 * the column existed, the WHERE clause did not.
 *
 * THE STATE SNAPSHOTS ARE SHOWN ON DEMAND, NOT IN THE TABLE. `beforeState` and
 * `afterState` are free-form JSONB whose shape each action chooses, so there is
 * no sensible column for them — but they are the most useful thing in an entry
 * once you have found it, which is why a row expands rather than linking away.
 */
@Component({
  selector: 'app-audit-page',
  imports: [Breadcrumb, DataTable, ReactiveFormsModule],
  templateUrl: './audit-page.html',
})
export class AuditPage implements OnInit {
  private readonly audit = inject(AuditService);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly rows = signal<readonly AuditEntry[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  protected readonly pageIndex = signal(0);
  protected readonly totalPages = signal(1);
  protected readonly totalItems = signal(0);

  /** Which row's state snapshots are expanded, by entry id. */
  protected readonly expanded = signal<string | null>(null);

  private readonly actorCell = viewChild.required<TemplateRef<{ $implicit: AuditEntry }>>('actorCell');
  private readonly targetCell = viewChild.required<TemplateRef<{ $implicit: AuditEntry }>>('targetCell');
  private readonly detailCell = viewChild.required<TemplateRef<{ $implicit: AuditEntry }>>('detailCell');

  protected readonly searchForm = this.formBuilder.nonNullable.group({
    actor: [''],
    action: [''],
    resourceType: [''],
    from: [''],
    to: [''],
  });

  protected readonly columns = computed<readonly ColumnDef<AuditEntry>[]>(() => [
    { header: 'When', value: (entry) => entry.createdAt },
    {
      header: 'Actor',
      // An entry with no actor is a real case, not missing data: a failed
      // login records the username that was tried and no actor id at all.
      value: (entry) => entry.actorUsername ?? 'system',
      template: this.actorCell(),
    },
    { header: 'Action', value: (entry) => entry.action },
    {
      header: 'Target',
      value: (entry) => `${entry.resourceType} ${entry.resourceId ?? ''}`.trim(),
      template: this.targetCell(),
    },
    { header: 'From', value: (entry) => entry.ipAddress ?? '—' },
    {
      header: '',
      value: () => '',
      sortable: false,
      cellClass: 'text-right',
      template: this.detailCell(),
    },
  ]);

  ngOnInit(): void {
    this.search();
  }

  protected search(page = 0): void {
    this.loading.set(true);
    this.error.set(null);
    this.pageIndex.set(page);
    this.expanded.set(null);

    const criteria = this.searchForm.getRawValue();

    this.audit.search({ ...criteria, page }).subscribe({
      next: (result) => {
        this.rows.set(result.items);
        this.totalPages.set(result.totalPages);
        this.totalItems.set(result.totalItems);
        this.loading.set(false);
      },
      error: (error: unknown) => {
        this.error.set(messageFrom(error));
        this.loading.set(false);
      },
    });
  }

  protected clearSearch(): void {
    this.searchForm.reset({ actor: '', action: '', resourceType: '', from: '', to: '' });
    this.search();
  }

  protected previousPage(): void {
    if (this.pageIndex() > 0) {
      this.search(this.pageIndex() - 1);
    }
  }

  protected nextPage(): void {
    if (this.pageIndex() + 1 < this.totalPages()) {
      this.search(this.pageIndex() + 1);
    }
  }

  protected toggleDetail(entry: AuditEntry): void {
    this.expanded.update((open) => (open === entry.id ? null : entry.id));
  }

  protected isExpanded(entry: AuditEntry): boolean {
    return this.expanded() === entry.id;
  }

  /**
   * Whether an entry has anything to expand.
   *
   * Many do not: a LOGIN_SUCCEEDED records who and when and has no before or
   * after. Offering a disclosure control that reveals nothing is worse than
   * offering none.
   */
  protected hasState(entry: AuditEntry): boolean {
    return entry.beforeState !== null || entry.afterState !== null;
  }

  /** Pretty-printed, because a JSONB snapshot on one line is unreadable. */
  protected format(state: Record<string, unknown> | null): string {
    return state === null ? '—' : JSON.stringify(state, null, 2);
  }
}

function messageFrom(error: unknown): string {
  const body = (error as { error?: { message?: unknown } } | null)?.error;

  if (body !== undefined && body !== null && typeof body.message === 'string') {
    return body.message;
  }

  const status = (error as { status?: unknown } | null)?.status;

  if (status === 403) {
    return 'Your account does not hold audit:read.';
  }

  return status === 0
    ? 'Could not reach the server. Check that the API gateway is running.'
    : 'That did not work. Try again.';
}
