import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Breadcrumb } from '../layout/breadcrumb';
import { CatalogService } from '../core/catalog.service';
import { HasPermission } from '../core/has-permission.directive';
import { InventoryService } from '../core/inventory.service';
import { OrderStats, OrderStatus, OrderSummary, OrdersService } from '../core/orders.service';
import { PermissionService } from '../core/permission.service';
import { ColumnDef, DataTable } from '../shared/data-table';

/** A point of the daily-orders line, in viewBox units plus what it means. */
export interface AreaPoint {
  readonly x: number;
  readonly y: number;
  readonly date: string;
  readonly count: number;
}

/** One horizontal bar of the status chart, in viewBox units. */
export interface StatusBar {
  readonly status: OrderStatus;
  readonly count: number;
  readonly y: number;
  readonly width: number;
  readonly labelY: number;
}

/*
 * THE SVG GEOMETRY LIVES HERE, NOT IN THE TEMPLATE.
 *
 * Every number below is a viewBox unit, and the viewBox is fixed while the
 * rendered width is 100% — so the charts scale with the card and nothing has to
 * measure the DOM or listen for a resize. That is the main reason hand-built SVG
 * is cheap here: a canvas-based library needs pixel dimensions and therefore a
 * ResizeObserver, where an SVG viewBox is responsive for free.
 */
const AREA = {
  width: 480,
  height: 160,
  padLeft: 34,
  padRight: 8,
  padTop: 12,
  padBottom: 22,
} as const;

const AREA_PLOT_W = AREA.width - AREA.padLeft - AREA.padRight;
const AREA_PLOT_H = AREA.height - AREA.padTop - AREA.padBottom;
const AREA_BASE_Y = AREA.padTop + AREA_PLOT_H;

const BARS = {
  width: 480,
  padLeft: 94,
  padRight: 36,
  padTop: 6,
  rowHeight: 24,
  barHeight: 14,
} as const;

const BARS_PLOT_W = BARS.width - BARS.padLeft - BARS.padRight;

/**
 * The dashboard home page — TASK-204.
 *
 * THIS PAGE HAD NO OWNING TASK UNTIL v11.18. TASK-134 mapped the template's
 * index.html to `/` and nothing in Phase 13 built it: 140 is internal users, 141
 * roles, 142 catalog, 143 inventory, 144 orders, 145 audit, 146 build config.
 * v11.17 found the gap and v11.18 recorded it as TASK-204, blocked on a charting
 * decision because Q-009 rules out the template's CDN Chart.js and inline
 * jQuery.
 *
 * THE CHARTS ARE HAND-BUILT SVG, AND THE BUDGET DECIDED IT (v11.56). The
 * dashboard builds at 492.49 kB against a 500 kB warning — 7.5 kB of headroom.
 * Chart.js is 160–250 kB minified and even a deliberately small charting library
 * is tens of kilobytes, so no library fits and the question was never really
 * open. Two SVG shapes cost nothing, and Angular renders SVG in a template
 * natively. Accepted cost: no tooltips, no animation and no axis auto-scaling
 * beyond what is written here. Reversal trigger: a third chart type, or
 * interaction beyond hover.
 *
 * THE STATUS CHART IS HORIZONTAL WHERE THE TEMPLATE'S WAS VERTICAL, and that is
 * a decision rather than a drift. The template plotted six months — "January",
 * "February" — which fit under vertical bars. This plots eight statuses, and
 * "PROCESSING" under a 44-unit-wide bar needs either rotation or truncation.
 * Horizontal rows put each label on its own line at full size with no rotation,
 * and reading eight categories down a column is easier than across one anyway.
 *
 * THE FOUR FIGURES COME FROM THREE SERVICES AND ONLY ONE NEW ENDPOINT. v11.55
 * audited this: no service exposes a summary endpoint, but every internal list
 * endpoint returns `totalElements` and already takes the filters these cards
 * need. So the stock count is `GET /admin/stock?belowReorder=true&size=1` and
 * the product count is the catalog listing filtered here — while "orders today"
 * and "awaiting payment" are read out of the stats response the charts already
 * fetched, costing no request at all. Four calls for the whole page.
 *
 * REQUESTS ARE GATED BY PERMISSION, NOT JUST THE MARKUP. `*appHasPermission`
 * hides a card, and a hidden card whose request still fired would put a 403 in
 * the console on every page load for every ORDER_MANAGER — the route requires
 * `order:read`, so a user here may well hold neither `product:read` nor
 * `inventory:read`. The checks in ngOnInit are what make that true.
 */
@Component({
  selector: 'app-home-page',
  imports: [Breadcrumb, DataTable, HasPermission, RouterLink],
  templateUrl: './home-page.html',
})
export class HomePage implements OnInit {
  private readonly orders = inject(OrdersService);
  private readonly inventory = inject(InventoryService);
  private readonly catalog = inject(CatalogService);
  private readonly permissions = inject(PermissionService);

  protected readonly stats = signal<OrderStats | null>(null);
  protected readonly recent = signal<readonly OrderSummary[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  /*
   * null MEANS "NOT KNOWN", AND THE CARD RENDERS AN EM DASH FOR IT.
   *
   * Three states have to be distinguishable on a figure card: not loaded yet,
   * failed, and genuinely zero. A `0` default would make a failed request look
   * like good news — "no items below reorder level" is exactly what an operator
   * wants to see and exactly the wrong thing to show them when the query never
   * ran. null covers the first two and `0` means zero.
   */
  protected readonly lowStock = signal<number | null>(null);
  protected readonly activeProducts = signal<number | null>(null);

  /** Today is the LAST point of the series, which runs oldest first. */
  protected readonly ordersToday = computed(() => {
    const series = this.stats()?.ordersPerDay ?? [];
    return series.length === 0 ? null : series[series.length - 1].count;
  });

  protected readonly awaitingPayment = computed(() => this.stats()?.countsByStatus.PENDING ?? null);

  /**
   * The line's vertical scale, and the reason it is a signal of its own.
   *
   * A series of all zeroes gives max 0, and dividing by it yields NaN — which
   * SVG renders as nothing at all, so the chart would simply be blank with no
   * error anywhere. The floor of 1 puts a flat line along the baseline instead,
   * which is the truthful picture of a quiet week.
   */
  protected readonly areaMax = computed(() =>
    Math.max(1, ...(this.stats()?.ordersPerDay ?? []).map((day) => day.count)),
  );

  protected readonly areaPoints = computed<readonly AreaPoint[]>(() => {
    const series = this.stats()?.ordersPerDay ?? [];
    const max = this.areaMax();

    /*
     * ONE GUARD FOR THE SINGLE-POINT CASE, not two. `days=1` is a legal request
     * and n-1 is then zero, so the step would be Infinity and every x NaN —
     * which SVG renders as nothing at all.
     *
     * This was first written with the guard in BOTH places: a `: 0` on the step
     * and a second ternary on x. A break probe removed the first and no test
     * failed, because the second already prevented the step from being read —
     * the fourth time this codebase has found a redundant guard hiding behind an
     * earlier branch (v11.33, v11.35 twice, v11.40). Choosing the x where the
     * step is chosen leaves one place for the condition to live, so breaking it
     * breaks something.
     */
    const xAt =
      series.length > 1
        ? (index: number) => AREA.padLeft + index * (AREA_PLOT_W / (series.length - 1))
        : () => AREA.padLeft + AREA_PLOT_W / 2;

    return series.map((day, index) => ({
      x: xAt(index),
      y: AREA_BASE_Y - (day.count / max) * AREA_PLOT_H,
      date: day.date,
      count: day.count,
    }));
  });

  /** The `points` attribute of the line itself. */
  protected readonly areaLine = computed(() =>
    this.areaPoints()
      .map((point) => `${round(point.x)},${round(point.y)}`)
      .join(' '),
  );

  /**
   * The same line closed down to the baseline, which is what makes it an AREA
   * chart rather than a line chart. One polygon, two extra vertices.
   */
  protected readonly areaFill = computed(() => {
    const points = this.areaPoints();
    if (points.length === 0) {
      return '';
    }

    const first = points[0];
    const last = points[points.length - 1];

    return [
      `${round(first.x)},${AREA_BASE_Y}`,
      ...points.map((point) => `${round(point.x)},${round(point.y)}`),
      `${round(last.x)},${AREA_BASE_Y}`,
    ].join(' ');
  });

  /**
   * Which x-axis labels to draw.
   *
   * SEVEN DATES ACROSS 438 UNITS OVERLAP, so this thins them: first, last, and
   * every other one between. A chart whose labels collide is less readable than
   * one with fewer labels, and the dots carry a `<title>` with the exact figure
   * for anything the axis does not say.
   */
  protected readonly areaLabels = computed(() => {
    const points = this.areaPoints();
    const stride = Math.max(1, Math.ceil(points.length / 5));

    return points
      .filter((_, index) => index % stride === 0 || index === points.length - 1)
      .map((point) => ({ x: point.x, text: dayLabel(point.date) }));
  });

  protected readonly statusBars = computed<readonly StatusBar[]>(() => {
    const counts = this.stats()?.countsByStatus;
    if (!counts) {
      return [];
    }

    /*
     * Object.entries PRESERVES THE SERVER'S KEY ORDER, which is why the backend
     * builds the map in an EnumMap: PENDING, CONFIRMED, PAID, … is roughly the
     * lifecycle order and therefore the order to draw them in. A local sort by
     * count would reorder the bars every time trade moved between states.
     */
    const entries = Object.entries(counts) as readonly [OrderStatus, number][];
    const max = Math.max(1, ...entries.map(([, count]) => count));

    return entries.map(([status, count], index) => {
      const top = BARS.padTop + index * BARS.rowHeight;
      return {
        status,
        count,
        y: top + (BARS.rowHeight - BARS.barHeight) / 2,
        width: (count / max) * BARS_PLOT_W,
        labelY: top + BARS.rowHeight / 2,
      };
    });
  });

  protected readonly barsHeight = computed(
    () => BARS.padTop * 2 + this.statusBars().length * BARS.rowHeight,
  );

  protected readonly columns = computed<readonly ColumnDef<OrderSummary>[]>(() => [
    { header: 'Order', value: (row) => row.orderNumber },
    { header: 'Customer', value: (row) => row.customerEmail },
    { header: 'Status', value: (row) => row.status },
    {
      header: 'Total',
      // The order's OWN currency, never a page-wide one: currency is a
      // per-variant attribute here and an order inherits its cart's, so two
      // rows of this table can legitimately be in different currencies.
      value: (row) => `${row.totalAmount} ${row.currency}`,
      cellClass: 'text-right',
    },
    { header: 'Placed', value: (row) => row.placedAt.slice(0, 16).replace('T', ' ') },
  ]);

  // Exposed for the template's viewBox attributes, which cannot read consts.
  protected readonly area = AREA;
  protected readonly bars = BARS;
  protected readonly areaBaseY = AREA_BASE_Y;
  protected readonly areaPadLeft = AREA.padLeft;
  protected readonly areaRightEdge = AREA.width - AREA.padRight;

  ngOnInit(): void {
    this.orders.stats().subscribe({
      next: (stats) => {
        this.stats.set(stats);
        this.loading.set(false);
      },
      error: () => {
        this.error.set('The order figures could not be loaded.');
        this.loading.set(false);
      },
    });

    /*
     * size=10, AND THE SORT IS THE SERVER'S. InternalOrderService hard-codes
     * placedAt DESC because idx_orders_placed_at is DESC — so "the ten most
     * recent" is the first page, and DataTable's own sorting is left alone
     * rather than re-sorting ten rows it was handed in the right order.
     */
    this.orders.search({ size: 10 }).subscribe({
      next: (page) => this.recent.set(page.content),
      error: () => this.error.set('The order figures could not be loaded.'),
    });

    // size=1: the figure is totalElements, so the row itself is waste. See the
    // class comment and v11.55.
    if (this.permissions.has('inventory:read')) {
      this.inventory.stock({ belowReorder: true, size: 1 }).subscribe({
        next: (page) => this.lowStock.set(page.totalElements),
        error: () => this.lowStock.set(null),
      });
    }

    /*
     * THE CATALOG LISTING IS UNPAGED AND INCLUDES ARCHIVED ROWS, so this one
     * cannot use the size=1 trick — there is no totalElements to read and no
     * status filter to send. It is counted here instead, and ACTIVE is the
     * figure that means something: DRAFT products are invisible to the shop and
     * ARCHIVED ones are deliberately still listed so they can be restored
     * (v11.21), so a raw row count would report stock the storefront cannot
     * sell.
     */
    if (this.permissions.has('product:read')) {
      this.catalog.products().subscribe({
        next: (products) =>
          this.activeProducts.set(products.filter((product) => product.status === 'ACTIVE').length),
        error: () => this.activeProducts.set(null),
      });
    }
  }
}

/** Two decimal places, so the SVG attributes stay readable in the DOM. */
function round(value: number): number {
  return Math.round(value * 100) / 100;
}

/**
 * `2026-11-28` to `28 Nov`.
 *
 * SLICED, NOT PARSED. `new Date('2026-11-28')` is read as UTC midnight and
 * then rendered in the local zone, so west of Greenwich it prints the 27th —
 * the same off-by-one-day the zone parameter exists to avoid, reintroduced at
 * the last step. The server already cut these dates in the viewer's zone; the
 * label must not re-interpret them.
 */
function dayLabel(isoDate: string): string {
  const months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
  const [, month, day] = isoDate.split('-');
  return `${Number(day)} ${months[Number(month) - 1] ?? month}`;
}
