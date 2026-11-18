import { NgTemplateOutlet } from '@angular/common';
import { Component, TemplateRef, computed, input, signal } from '@angular/core';

/** One column of a DataTable. */
export interface ColumnDef<T> {
  /** Shown in the header. */
  readonly header: string;

  /**
   * Pulls the cell's value out of a row.
   *
   * A FUNCTION RATHER THAN A KEY NAME, so a column can render something the
   * row does not literally contain — a role list joined into a string, a date
   * formatted, a count derived. A key-based API would have forced every such
   * column out of the component and into bespoke markup, which is how the
   * "reusable" table stops being reused.
   *
   * REQUIRED EVEN WHEN `template` IS SET, because sorting and searching work
   * on text and a badge is not text. A status column that renders a coloured
   * pill still sorts and filters on the word inside it — which is what makes
   * typing "suspended" into the search box find the suspended rows.
   */
  readonly value: (row: T) => string;

  /**
   * Optional custom rendering, receiving the row as `$implicit`.
   *
   *     <ng-template #statusCell let-user>
   *       <span class="badge">{{ user.status }}</span>
   *     </ng-template>
   *
   * Without this the component could only ever render strings, and the first
   * page needing a button or a badge would have to abandon it — which is how
   * a shared table lasts exactly one caller.
   */
  readonly template?: TemplateRef<{ $implicit: T }>;

  /** Sortable unless set false; sorting compares the `value` output. */
  readonly sortable?: boolean;

  /** Optional class for the cell, e.g. 'text-right'. */
  readonly cellClass?: string;
}

type SortDirection = 'asc' | 'desc';

/**
 * The dashboard's table — TASK-140, and deliberately built to be reused.
 *
 * THIS IS THE FIRST TABLE IN THE DASHBOARD AND FOUR LATER PAGES COPY IT:
 * TASK-142 (catalog), TASK-143 (inventory), TASK-144 (orders) and TASK-205
 * (customers) are all `tables.html` in TASK-134's mapping. Writing the fifth
 * one bespoke is how five pages end up with five different ideas of what
 * "sort" means.
 *
 * NO DataTables, NO GRID LIBRARY — Q-009. The template drives `tables.html`
 * with jQuery DataTables loaded from a CDN, which the resolution rules out
 * twice over. The styling is still the template's: `.table`, `.table-bordered`
 * and the header markup are reproduced exactly, so this looks like the pages
 * beside it while owing nothing to the plugin.
 *
 * SORTING, FILTERING AND PAGING ARE CLIENT-SIDE BY NECESSITY, NOT BY CHOICE.
 * `GET /api/v1/internal/users` returns a plain `List<InternalUserResponse>`
 * with no page, size, sort or search parameter, so there is nowhere for a
 * server-side request to send them. That is fine for a staff directory of
 * tens of rows and wrong for an order history of thousands — so the component
 * takes `rows` rather than fetching, and the day an endpoint starts paging,
 * this file changes and the pages using it do not.
 *
 * ROWS ARE NEVER MUTATED. Sorting copies before it sorts, because
 * Array.prototype.sort is in-place and sorting a signal's value under it
 * mutates the caller's array without notifying anything that reads it.
 */
@Component({
  selector: 'app-data-table',
  imports: [NgTemplateOutlet],
  templateUrl: './data-table.html',
})
export class DataTable<T> {
  readonly rows = input.required<readonly T[]>();
  readonly columns = input.required<readonly ColumnDef<T>[]>();

  /** Shown when there is nothing to list, so an empty table is never blank. */
  readonly emptyMessage = input('Nothing to show.');

  /** Hides the search box when false; the filter still works if set. */
  readonly searchable = input(true);

  readonly pageSize = input(25);

  protected readonly search = signal('');
  protected readonly sortColumn = signal<number | null>(null);
  protected readonly sortDirection = signal<SortDirection>('asc');
  protected readonly pageIndex = signal(0);

  /**
   * Matches the search across EVERY column's rendered value, not a named
   * subset. What the user sees is what they search, which is the behaviour
   * DataTables had and the one people expect from a box above a table.
   */
  protected readonly filtered = computed<readonly T[]>(() => {
    const term = this.search().trim().toLowerCase();
    if (term.length === 0) {
      return this.rows();
    }

    const columns = this.columns();
    return this.rows().filter((row) =>
      columns.some((column) => column.value(row).toLowerCase().includes(term)),
    );
  });

  protected readonly sorted = computed<readonly T[]>(() => {
    const index = this.sortColumn();
    const rows = this.filtered();

    if (index === null) {
      return rows;
    }

    const column = this.columns()[index];
    const factor = this.sortDirection() === 'asc' ? 1 : -1;

    // Copy first: sort() is in-place, and sorting the filtered array would
    // mutate this.rows() itself when no filter is active.
    return [...rows].sort(
      (left, right) =>
        factor * column.value(left).localeCompare(column.value(right), undefined, { numeric: true }),
    );
  });

  protected readonly pageCount = computed(() =>
    Math.max(1, Math.ceil(this.sorted().length / this.pageSize())),
  );

  /**
   * The rows actually rendered.
   *
   * Clamps the page index rather than trusting it: filtering down to three
   * rows while sitting on page four would otherwise render an empty table
   * with no indication that the data is elsewhere.
   */
  protected readonly page = computed<readonly T[]>(() => {
    const rows = this.sorted();
    const size = this.pageSize();
    const start = Math.min(this.pageIndex(), this.pageCount() - 1) * size;

    return rows.slice(start, start + size);
  });

  /** 1-based, for display. Clamped the same way `page` is. */
  protected readonly currentPage = computed(() =>
    Math.min(this.pageIndex(), this.pageCount() - 1) + 1,
  );

  protected toggleSort(index: number): void {
    if (this.columns()[index].sortable === false) {
      return;
    }

    if (this.sortColumn() === index) {
      this.sortDirection.update((direction) => (direction === 'asc' ? 'desc' : 'asc'));
    } else {
      this.sortColumn.set(index);
      this.sortDirection.set('asc');
    }

    // A re-sort shows different rows first, so staying on page four would hide
    // the result of the thing the user just clicked.
    this.pageIndex.set(0);
  }

  protected onSearch(term: string): void {
    this.search.set(term);
    this.pageIndex.set(0);
  }

  protected previousPage(): void {
    this.pageIndex.update((index) => Math.max(0, index - 1));
  }

  protected nextPage(): void {
    this.pageIndex.update((index) => Math.min(this.pageCount() - 1, index + 1));
  }

  protected sortIndicator(index: number): string {
    if (this.sortColumn() !== index) {
      return '';
    }
    return this.sortDirection() === 'asc' ? '▲' : '▼';
  }
}
