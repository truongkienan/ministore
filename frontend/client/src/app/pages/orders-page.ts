import { Component, computed, inject, input } from '@angular/core';
import { HttpErrorResponse, httpResource } from '@angular/common/http';
import { Router, RouterLink } from '@angular/router';
import { CHECKOUT } from '../core/api.config';
import { ORDERS_PAGE_SIZE, isOrderStatus } from '../core/order.service';
import { ORDER_STATUSES, OrderSummary } from '../core/order.types';
import { PageResponse } from '../core/shop.types';
import { Pagination } from '../shared/pagination';
import { formatPrice } from '../core/money';
import { messageFor } from '../core/api-error';
import { ScrollReveal } from '../shared/scroll-reveal';

/**
 * Order history — TASK-130.
 *
 * BUILT WITHOUT ITS DECLARED DEPENDENCY ON TASK-129, which v11.38 records as a
 * deliberate break: TASK-129 chains to Q-007 and nothing here needs anything
 * PayPal provides. Its real dependencies, TASK-094 and TASK-095, have been done
 * since 2026-10-30.
 *
 * THE FILTER LIVES IN THE URL, as the shop's do (v11.33) — `/orders?status=SHIPPED`
 * is shareable, the back button walks the filter history, and
 * `withComponentInputBinding` delivers it as an input for free. The inputs are
 * nullable with their fallbacks in computeds, because a missing query parameter
 * is bound as `undefined` over any declared default (v11.32).
 *
 * AN UNKNOWN STATUS IS DROPPED, NOT FORWARDED. The parameter binds to a Spring
 * enum, so `?status=NONSENSE` is a 400 before any handler runs — probed, and
 * the message names neither the parameter nor the allowed values. A shopper who
 * edits the URL would otherwise see an error they did not cause and cannot
 * read.
 *
 * AND "ALL" OMITS THE PARAMETER rather than sending it blank, the same rule the
 * shop's `sort` needed: the server reads absence as no filter, where `status=`
 * is an empty enum value.
 *
 * A LIST ROW CANNOT SHOW AN ITEM COUNT. `OrderSummaryResponse` carries no lines
 * and no count on purpose — the server's comment explains that lines cannot be
 * paginated in the database and an honest count would be a second grouped
 * query — so the row shows dates, totals and statuses, which is what it has.
 */
@Component({
  selector: 'app-orders-page',
  imports: [Pagination, RouterLink, ScrollReveal],
  templateUrl: './orders-page.html',
})
export class OrdersPage {
  private readonly router = inject(Router);

  readonly status = input<string | undefined>(undefined);
  readonly page = input<string | undefined>(undefined);

  protected readonly statuses = ORDER_STATUSES;

  /** Only a value the server will accept survives; anything else is "all". */
  protected readonly activeStatus = computed<string | null>(() => {
    const raw = this.status();
    return isOrderStatus(raw) ? raw : null;
  });

  protected readonly pageIndex = computed(() => {
    const parsed = Number.parseInt(this.page() ?? '0', 10);
    return Number.isFinite(parsed) && parsed > 0 ? parsed : 0;
  });

  protected readonly orders = httpResource<PageResponse<OrderSummary>>(() => {
    const params: Record<string, string | number> = {
      page: this.pageIndex(),
      size: ORDERS_PAGE_SIZE,
    };
    const status = this.activeStatus();
    if (status !== null) {
      params['status'] = status;
    }
    return { url: CHECKOUT.orders, params };
  });

  /** hasValue(), never value()?. — reading an errored resource THROWS (v11.34). */
  protected readonly rows = computed<readonly OrderSummary[]>(() =>
    this.orders.hasValue() ? this.orders.value().content : [],
  );

  protected readonly total = computed(() =>
    this.orders.hasValue() ? this.orders.value().totalElements : 0,
  );

  protected readonly isEmpty = computed(() => this.total() === 0);

  /**
   * The pager's four numbers, read through hasValue() rather than `value()!`.
   *
   * THE TEMPLATE'S BRANCH ORDER ALREADY MAKES `value()!` SAFE HERE — the error
   * branch is tested before this one, and `isEmpty()` is true whenever there is
   * no value at all — but that is precisely the arrangement v11.33 and v11.35
   * caught twice: correct only because of where a branch sits, and silently
   * wrong the moment one moves. Reading through hasValue() is correct wherever
   * it ends up, and an errored resource throws on `value()` (v11.34).
   */
  protected readonly pager = computed(() => {
    if (!this.orders.hasValue()) {
      return { page: 0, totalPages: 0, first: true, last: true };
    }
    const value = this.orders.value();
    return {
      page: value.page,
      totalPages: value.totalPages,
      first: value.first,
      last: value.last,
    };
  });

  protected readonly errorMessage = computed(() => {
    const error = this.orders.error();
    if (error === undefined) {
      return null;
    }
    return error instanceof HttpErrorResponse
      ? messageFor(error)
      : 'Something went wrong. Please try again.';
  });

  protected money(row: OrderSummary): string {
    return formatPrice(Number(row.totalAmount), row.currency);
  }

  protected placedOn(row: OrderSummary): string {
    return new Date(row.placedAt).toLocaleDateString();
  }

  /** Any filter change resets to page 0: filtering from page 4 onto a shorter
   *  result set otherwise shows an empty list that is not empty (v11.33). */
  protected filterBy(status: string | null): void {
    void this.router.navigate([], {
      queryParams: { status, page: null },
      queryParamsHandling: 'merge',
    });
  }

  protected goToPage(index: number): void {
    void this.router.navigate([], {
      queryParams: { page: index === 0 ? null : index },
      queryParamsHandling: 'merge',
    });
  }
}
