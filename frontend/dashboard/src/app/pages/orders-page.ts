import { Component, OnInit, TemplateRef, computed, inject, input, signal, viewChild } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Breadcrumb } from '../layout/breadcrumb';
import { HasPermission } from '../core/has-permission.directive';
import {
  OrderDetail,
  OrderStatus,
  OrderSummary,
  OrdersService,
} from '../core/orders.service';
import { ColumnDef, DataTable } from '../shared/data-table';

/** The eight values, for the search filter only — never for deciding transitions. */
const ALL_STATUSES: readonly OrderStatus[] = [
  'PENDING',
  'PAID',
  'CONFIRMED',
  'PROCESSING',
  'SHIPPED',
  'DELIVERED',
  'CANCELLED',
  'REFUNDED',
];

type Panel =
  | { readonly kind: 'none' }
  | { readonly kind: 'detail' }
  | { readonly kind: 'confirm'; readonly to: OrderStatus };

/**
 * Order search, detail and status advancement — TASK-144.
 *
 * THE DASHBOARD KEEPS NO COPY OF THE STATE MACHINE. The expected result is
 * "an internal user can process an order from confirmed to delivered;
 * disallowed transitions are not offered", and the transitions come from
 * `allowedTransitions` on the detail response — computed server-side from
 * OrderTransition, which calls itself the single source of truth for the order
 * lifecycle. The page renders one button per allowed status and has no opinion
 * about which those are.
 *
 * THE LIST OF EIGHT ABOVE IS FOR THE SEARCH FILTER AND NOTHING ELSE. Filtering
 * by REFUNDED is a legitimate query; offering REFUNDED as a next step is not,
 * and the two never share a code path. Using ALL_STATUSES to build advancement
 * buttons would reintroduce exactly the duplication the server field exists to
 * avoid.
 *
 * SEARCH IS SERVER-SIDE, unlike every other page in this dashboard.
 * `DataTable`'s own filter searches the rows it was handed, which for a paged
 * order history means one page — so it is turned off here and the endpoint's
 * status, email, orderNumber and date-range parameters do the work.
 *
 * TWO TEXT FIELDS ON THE CONFIRMATION, KEPT APART BECAUSE THE SERVER SAYS SO.
 * OrderStatusChangeRequest's comment: "which one a staff member types into
 * decides who reads it... a single 'notes' box is how a note about a customer
 * ends up on that customer's tracking page." `reason` is published verbatim on
 * the customer's tracking timeline; `internalNote` is staff-only.
 */
@Component({
  selector: 'app-orders-page',
  imports: [Breadcrumb, DataTable, HasPermission, ReactiveFormsModule],
  templateUrl: './orders-page.html',
})
export class OrdersPage implements OnInit {
  private readonly orders = inject(OrdersService);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly statuses = ALL_STATUSES;

  protected readonly rows = signal<readonly OrderSummary[]>([]);
  protected readonly detail = signal<OrderDetail | null>(null);
  protected readonly loading = signal(true);
  protected readonly loadingDetail = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly panel = signal<Panel>({ kind: 'none' });

  protected readonly pageIndex = signal(0);
  protected readonly totalPages = signal(1);
  protected readonly totalOrders = signal(0);

  private readonly statusCell = viewChild.required<TemplateRef<{ $implicit: OrderSummary }>>('statusCell');
  private readonly actionsCell = viewChild.required<TemplateRef<{ $implicit: OrderSummary }>>('actionsCell');

  protected readonly searchForm = this.formBuilder.nonNullable.group({
    status: [''],
    customerEmail: [''],
    orderNumber: [''],
    placedFrom: [''],
    placedTo: [''],
  });

  protected readonly changeForm = this.formBuilder.nonNullable.group({
    reason: ['', Validators.maxLength(255)],
    internalNote: ['', Validators.maxLength(500)],
  });

  protected readonly columns = computed<readonly ColumnDef<OrderSummary>[]>(() => [
    { header: 'Order', value: (order) => order.orderNumber },
    { header: 'Placed', value: (order) => order.placedAt },
    { header: 'Customer', value: (order) => order.customerEmail },
    { header: 'Payment', value: (order) => order.paymentMethod },
    {
      header: 'Total',
      value: (order) => `${order.totalAmount} ${order.currency}`,
      cellClass: 'text-right',
    },
    { header: 'Status', value: (order) => order.status, template: this.statusCell() },
    {
      header: '',
      value: () => '',
      sortable: false,
      cellClass: 'text-right',
      template: this.actionsCell(),
    },
  ]);

  /**
   * A status to pre-select, supplied as `?status=PENDING` — TASK-204.
   *
   * THE HOME PAGE'S "Awaiting payment" CARD LINKS HERE AND THE LINK HAS TO BE
   * TRUE. That card shows how many orders are PENDING; a link that landed on
   * the unfiltered listing would put a different set of rows in front of the
   * operator from the number they just clicked, which reads as the figure being
   * wrong. Added here rather than dropping the filter from the link, because
   * "view the thing this number counts" is the only useful destination.
   *
   * NULLABLE AND COALESCED, not `input('')` — v11.32. Under
   * withComponentInputBinding a missing query parameter is bound as `undefined`
   * and OVERWRITES a declared default, so a typed `string` input would hold
   * undefined and the form would be reset with it.
   *
   * NOT VALIDATED AGAINST ALL_STATUSES here. An unknown value fails the
   * `<select>` match and leaves the control empty, which is the same outcome as
   * omitting it; sending it on would be a 400 from enum conversion. The select
   * is the validator.
   */
  readonly status = input<string | undefined>(undefined);

  ngOnInit(): void {
    const requested = this.status();
    if (requested) {
      this.searchForm.patchValue({ status: requested });
    }

    this.search();
  }

  protected search(page = 0): void {
    this.loading.set(true);
    this.error.set(null);
    this.pageIndex.set(page);

    const criteria = this.searchForm.getRawValue();

    this.orders
      .search({
        status: criteria.status as OrderStatus | '',
        customerEmail: criteria.customerEmail,
        orderNumber: criteria.orderNumber,
        placedFrom: criteria.placedFrom,
        placedTo: criteria.placedTo,
        page,
      })
      .subscribe({
        next: (result) => {
          this.rows.set(result.content);
          this.totalPages.set(result.totalPages);
          this.totalOrders.set(result.totalElements);
          this.loading.set(false);
        },
        error: (error: unknown) => {
          this.error.set(messageFrom(error));
          this.loading.set(false);
        },
      });
  }

  protected clearSearch(): void {
    this.searchForm.reset({
      status: '',
      customerEmail: '',
      orderNumber: '',
      placedFrom: '',
      placedTo: '',
    });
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

  // ---- detail -------------------------------------------------------------

  protected open(order: OrderSummary): void {
    this.notice.set(null);
    this.detail.set(null);
    this.loadingDetail.set(true);
    this.panel.set({ kind: 'detail' });

    this.orders.detail(order.id).subscribe({
      next: (full) => {
        this.detail.set(full);
        this.loadingDetail.set(false);
      },
      error: (error: unknown) => {
        this.error.set(messageFrom(error));
        this.loadingDetail.set(false);
      },
    });
  }

  protected closePanel(): void {
    this.panel.set({ kind: 'none' });
    this.detail.set(null);
  }

  /**
   * Opens the confirmation for one transition.
   *
   * "with confirmation" is the task's own wording, and it earns its place here:
   * several of these are irreversible. CANCELLED from PAID needs a refund,
   * SHIPPED cannot be undone, and the reason text reaches the customer.
   */
  protected confirm(to: OrderStatus): void {
    this.changeForm.reset({ reason: '', internalNote: '' });
    this.notice.set(null);
    this.panel.set({ kind: 'confirm', to });
  }

  protected backToDetail(): void {
    this.panel.set({ kind: 'detail' });
  }

  protected applyChange(order: OrderDetail, to: OrderStatus): void {
    if (this.changeForm.invalid || this.busy()) {
      this.changeForm.markAllAsTouched();
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    const value = this.changeForm.getRawValue();

    this.orders
      .changeStatus(order.id, {
        status: to,
        // Omitted rather than sent empty: both are optional server-side, and
        // an empty reason would appear as a blank entry on the customer's
        // tracking timeline.
        reason: value.reason.trim() === '' ? undefined : value.reason.trim(),
        internalNote: value.internalNote.trim() === '' ? undefined : value.internalNote.trim(),
      })
      .subscribe({
        next: (updated) => {
          this.busy.set(false);
          // The response carries the NEW allowedTransitions, so the detail
          // panel's buttons refresh from the server rather than being guessed.
          this.detail.set(updated);
          this.panel.set({ kind: 'detail' });
          this.notice.set(`${updated.orderNumber} is now ${updated.status}.`);
          this.search(this.pageIndex());
        },
        error: (error: unknown) => {
          this.busy.set(false);
          this.error.set(messageFrom(error));
        },
      });
  }

  protected badgeClass(status: OrderStatus): string {
    switch (status) {
      case 'DELIVERED':
      case 'PAID':
        return 'badge badge-success';
      case 'CANCELLED':
      case 'REFUNDED':
        return 'badge badge-danger';
      case 'SHIPPED':
      case 'PROCESSING':
        return 'badge badge-info';
      case 'CONFIRMED':
        return 'badge badge-primary';
      default:
        return 'badge badge-warning';
    }
  }

  /**
   * A warning for the transitions a staff member should think twice about.
   *
   * Taken from the state machine's own recorded reasoning rather than invented:
   * cancelling a PAID order needs a refund, and SHIPPED has no cancel edge at
   * all because a parcel in transit cannot be un-sent.
   */
  protected caution(from: OrderStatus, to: OrderStatus): string | null {
    if (to === 'CANCELLED' && (from === 'PAID' || from === 'CONFIRMED' || from === 'PROCESSING')) {
      return 'This order has been paid or confirmed. Cancelling it will need a refund handled separately.';
    }
    if (to === 'SHIPPED') {
      return 'Once shipped, an order cannot be cancelled — a return is a separate process.';
    }
    if (to === 'DELIVERED') {
      return 'For a cash-on-delivery order, mark it PAID once the money is collected.';
    }
    return null;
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
