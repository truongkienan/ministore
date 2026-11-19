import { Component, OnInit, TemplateRef, computed, inject, signal, viewChild } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { toSignal } from '@angular/core/rxjs-interop';
import { Breadcrumb } from '../layout/breadcrumb';
import { HasPermission } from '../core/has-permission.directive';
import { AdjustmentType, InventoryService, Movement, StockRow } from '../core/inventory.service';
import { ColumnDef, DataTable } from '../shared/data-table';

type Panel =
  | { readonly kind: 'none' }
  | { readonly kind: 'adjust'; readonly row: StockRow }
  | { readonly kind: 'history'; readonly row: StockRow };

/**
 * Stock levels, adjustments and movement history — TASK-143.
 *
 * THE EXPECTED RESULT IS "a stock adjustment changes availability and is
 * recorded in the movement log", AND NEITHER HALF WAS REACHABLE BEFORE THIS
 * TASK. Part 1 added POST /admin/stock/adjust and GET /admin/stock/movements,
 * closing a gap recorded in v6.7 and hit again in v9.7. This page is the first
 * thing that can raise stock without a direct UPDATE.
 *
 * LOW STOCK IS THE SERVER'S VERDICT, NOT A LOCAL COMPARISON. StockResponse
 * carries `belowReorderLevel`, and `Inventory` defines it as
 * available <= reorderLevel — which counts reserved units as gone. Recomputing
 * it here would be a second definition of "low", free to drift from the one the
 * filter query uses.
 *
 * ADJUSTMENTS ARE DELTAS, AND THE FORM SAYS SO. An absolute "set stock to 47"
 * races: two concurrent sets both succeed and one is lost, where two deltas
 * compose. A stocktake is entered as the difference, which is also what the
 * reason field is for — "Stocktake: 3 missing" explains a -3 in a way that a
 * new total never does.
 *
 * THE REASON IS REQUIRED because the task asks for it in those words, and
 * because a movement log whose rows do not say why they happened answers "when
 * did this change" and never "should it have".
 */
@Component({
  selector: 'app-inventory-page',
  imports: [Breadcrumb, DataTable, HasPermission, ReactiveFormsModule],
  templateUrl: './inventory-page.html',
})
export class InventoryPage implements OnInit {
  private readonly inventory = inject(InventoryService);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly rows = signal<readonly StockRow[]>([]);
  protected readonly movements = signal<readonly Movement[]>([]);
  protected readonly loading = signal(true);
  protected readonly loadingHistory = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly panel = signal<Panel>({ kind: 'none' });

  /** Filters the listing to rows at or below their reorder level. */
  protected readonly lowOnly = signal(false);

  private readonly availableCell = viewChild.required<TemplateRef<{ $implicit: StockRow }>>('availableCell');
  private readonly actionsCell = viewChild.required<TemplateRef<{ $implicit: StockRow }>>('actionsCell');

  protected readonly form = this.formBuilder.nonNullable.group({
    type: ['RECEIPT' as AdjustmentType, Validators.required],
    quantity: [0, [Validators.required, Validators.pattern(/^-?\d+$/)]],
    reason: ['', [Validators.required, Validators.maxLength(255)]],
  });

  protected readonly columns = computed<readonly ColumnDef<StockRow>[]>(() => [
    { header: 'Variant', value: (row) => row.variantId },
    { header: 'Warehouse', value: (row) => row.warehouseCode ?? '—' },
    { header: 'On hand', value: (row) => String(row.quantityOnHand), cellClass: 'text-right' },
    { header: 'Reserved', value: (row) => String(row.quantityReserved), cellClass: 'text-right' },
    {
      header: 'Available',
      // Searching "low" finds the low rows, because the value includes the
      // word the badge renders.
      value: (row) => `${row.available}${row.belowReorderLevel ? ' low' : ''}`,
      cellClass: 'text-right',
      template: this.availableCell(),
    },
    { header: 'Reorder at', value: (row) => String(row.reorderLevel), cellClass: 'text-right' },
    {
      header: '',
      value: () => '',
      sortable: false,
      cellClass: 'text-right',
      template: this.actionsCell(),
    },
  ]);

  /**
   * The quantity, as a signal.
   *
   * REQUIRED, AND THE FIRST VERSION DID NOT HAVE IT. `effect` below read
   * `form.controls.quantity.value` directly — a FormControl's value is not a
   * signal, so computed() registered no dependency on it and the preview never
   * recomputed. It rendered nothing, threw nothing, and looked like a feature.
   * Caught by the test that asserts the preview text appears.
   */
  private readonly quantityValue = toSignal(this.form.controls.quantity.valueChanges, {
    initialValue: 0,
  });

  /** A hint under the quantity field, so the sign's meaning is never guessed. */
  protected readonly effect = computed<string | null>(() => {
    const quantity = Number(this.quantityValue());
    if (!Number.isFinite(quantity) || quantity === 0) {
      return null;
    }

    const open = this.panel();
    if (open.kind !== 'adjust') {
      return null;
    }

    const resulting = open.row.quantityOnHand + quantity;
    return `On hand ${open.row.quantityOnHand} → ${resulting}, available ${open.row.available} → ${resulting - open.row.quantityReserved}.`;
  });

  ngOnInit(): void {
    this.reload();
  }

  protected reload(): void {
    this.loading.set(true);
    this.error.set(null);

    this.inventory.stock({ belowReorder: this.lowOnly(), size: 100 }).subscribe({
      next: (page) => {
        this.rows.set(page.content);
        this.loading.set(false);
      },
      error: (error: unknown) => {
        this.error.set(messageFrom(error));
        this.loading.set(false);
      },
    });
  }

  protected toggleLowOnly(): void {
    this.lowOnly.update((only) => !only);
    this.reload();
  }

  // ---- panels -------------------------------------------------------------

  protected openAdjust(row: StockRow): void {
    this.form.reset({ type: 'RECEIPT', quantity: 0, reason: '' });
    this.notice.set(null);
    this.panel.set({ kind: 'adjust', row });
  }

  protected openHistory(row: StockRow): void {
    this.notice.set(null);
    this.movements.set([]);
    this.loadingHistory.set(true);
    this.panel.set({ kind: 'history', row });

    this.inventory.movements({ variantId: row.variantId, size: 50 }).subscribe({
      next: (page) => {
        this.movements.set(page.content);
        this.loadingHistory.set(false);
      },
      error: (error: unknown) => {
        this.error.set(messageFrom(error));
        this.loadingHistory.set(false);
      },
    });
  }

  protected closePanel(): void {
    this.panel.set({ kind: 'none' });
  }

  // ---- actions ------------------------------------------------------------

  protected submit(row: StockRow): void {
    if (this.form.invalid || this.busy()) {
      this.form.markAllAsTouched();
      return;
    }

    const value = this.form.getRawValue();
    const quantity = Number(value.quantity);

    if (quantity === 0) {
      // Refused here as well as server-side, so the obvious mistake does not
      // need a round trip to explain itself.
      this.error.set('An adjustment of zero changes nothing.');
      return;
    }

    if (value.type === 'RECEIPT' && quantity < 0) {
      this.error.set('A receipt must be positive. Choose Correction to remove stock.');
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.inventory
      .adjust({ variantId: row.variantId, type: value.type, quantity, reason: value.reason })
      .subscribe({
        next: (updated) => {
          this.busy.set(false);
          this.closePanel();
          this.notice.set(
            `${value.type === 'RECEIPT' ? 'Received' : 'Adjusted'} ${quantity} — available is now ${updated.available}.`,
          );
          this.reload();
        },
        error: (error: unknown) => {
          this.busy.set(false);
          // ADJUSTMENT_WOULD_BREAK_STOCK names the reserved quantity, which is
          // the part that explains why a plausible number was refused.
          this.error.set(messageFrom(error));
        },
      });
  }

  /** Signed as stored, so the sign carries the meaning rather than the type. */
  protected movementClass(movement: Movement): string {
    return movement.quantity < 0 ? 'text-danger' : 'text-success';
  }

  protected signed(quantity: number): string {
    return quantity > 0 ? `+${quantity}` : String(quantity);
  }
}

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
