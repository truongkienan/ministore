import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from './api.config';

/** common's PageResponse, as every paged endpoint returns it. */
export interface Page<T> {
  readonly content: readonly T[];
  readonly page: number;
  readonly size: number;
  readonly totalElements: number;
  readonly totalPages: number;
  readonly first: boolean;
  readonly last: boolean;
}

/** StockResponse. `available` and `belowReorderLevel` are derived server-side. */
export interface StockRow {
  readonly variantId: string;
  readonly warehouseId: string;
  readonly warehouseCode: string | null;
  readonly quantityOnHand: number;
  readonly quantityReserved: number;
  readonly available: number;
  readonly reorderLevel: number;

  /** available <= reorderLevel. The low-stock highlight reads this, not a local sum. */
  readonly belowReorderLevel: boolean;

  readonly version: number;
  readonly updatedAt: string;
}

/** MovementRecordResponse — one row of the log. */
export interface Movement {
  readonly id: string;
  readonly variantId: string;
  readonly warehouseId: string;
  readonly type: string;

  /** Signed by effect on sellable stock: negative for RESERVE and SHIP. */
  readonly quantity: number;

  readonly referenceType: string | null;
  readonly referenceId: string | null;
  readonly note: string | null;
  readonly createdAt: string;
}

/** RECEIPT for arriving stock, ADJUST for a correction. */
export type AdjustmentType = 'RECEIPT' | 'ADJUST';

export interface AdjustmentInput {
  readonly variantId: string;
  readonly type: AdjustmentType;
  readonly quantity: number;
  readonly reason: string;
}

const STOCK = `${API_BASE_URL}/api/v1/admin/stock`;
const MOVEMENTS = `${STOCK}/movements`;

/**
 * Stock levels, adjustments and the movement log — TASK-143.
 *
 * TWO OF THESE ENDPOINTS ARE NEW IN THIS TASK. The listing has existed since
 * TASK-073, but nothing could change how much stock existed and nothing could
 * read the movement log — gaps recorded in v6.7 and again in v9.7, which raised
 * stock with a direct UPDATE during a live run.
 *
 * `belowReorderLevel` ARRIVES COMPUTED. The low-stock highlight reads it rather
 * than comparing available to reorderLevel here, so the dashboard and the
 * server can never disagree about what "low" means — and `Inventory` already
 * defines it as available <= reorderLevel, which counts held stock as gone.
 */
@Injectable({ providedIn: 'root' })
export class InventoryService {
  private readonly http = inject(HttpClient);

  /** Paged. `belowReorder` filters to rows at or under their reorder level. */
  stock(options: { belowReorder?: boolean; page?: number; size?: number } = {}): Observable<Page<StockRow>> {
    const params = new URLSearchParams();
    params.set('belowReorder', String(options.belowReorder ?? false));
    params.set('page', String(options.page ?? 0));
    params.set('size', String(options.size ?? 20));

    return this.http.get<Page<StockRow>>(`${STOCK}?${params.toString()}`);
  }

  /**
   * Applies a receipt or a correction.
   *
   * `quantity` IS SIGNED AND IS A DELTA, not a new total. An absolute value
   * races — two concurrent set-to-47 calls both succeed and one is lost — where
   * deltas compose. A stocktake is sent as the difference.
   *
   * The server refuses: zero, a negative RECEIPT, an order-flow type, a
   * missing reason, and any delta that would take on-hand below zero OR below
   * what is already reserved. That last one is the surprising one and its
   * message names the reserved quantity, so it is shown verbatim.
   */
  adjust(input: AdjustmentInput): Observable<StockRow> {
    return this.http.post<StockRow>(`${STOCK}/adjust`, input);
  }

  /** The movement log, newest first. Omit variantId for every variant. */
  movements(options: { variantId?: string; page?: number; size?: number } = {}): Observable<Page<Movement>> {
    const params = new URLSearchParams();
    if (options.variantId) {
      params.set('variantId', options.variantId);
    }
    params.set('page', String(options.page ?? 0));
    params.set('size', String(options.size ?? 20));

    return this.http.get<Page<Movement>>(`${MOVEMENTS}?${params.toString()}`);
  }
}
