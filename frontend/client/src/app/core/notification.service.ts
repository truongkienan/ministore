import { HttpClient } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Observable, tap } from 'rxjs';
import { NOTIFICATIONS } from './api.config';
import { PageResponse } from './shop.types';

/** One notification as the shopper sees it. */
export interface CustomerNotification {
  readonly id: string;
  readonly type: string;
  readonly subject: string;
  readonly body: string;
  readonly read: boolean;
  readonly createdAt: string;
}

interface UnreadCount {
  readonly unread: number;
}

interface Marked {
  readonly marked: number;
}

/**
 * The shopper's notifications — TASK-132.
 *
 * ---------------------------------------------------------------------------
 * THE BADGE IS A SIGNAL ON THE SERVICE, NOT STATE IN THE NAV.
 * ---------------------------------------------------------------------------
 * `CartService.totalQuantity` already works this way, and the reason is the
 * same: the bell is rendered on every page, while the thing that changes it —
 * opening the list, marking one read — happens somewhere else entirely. A
 * count held by the nav component would go stale on every page but the one
 * that updated it, which v11.36 records happening to the cart badge.
 *
 * Every write therefore refreshes the count itself rather than leaving each
 * caller to remember.
 *
 * ---------------------------------------------------------------------------
 * THE COUNT IS A SEPARATE REQUEST, DELIBERATELY.
 * ---------------------------------------------------------------------------
 * The server exposes `/unread-count` as its own endpoint so a badge can be
 * drawn without fetching a page of notifications. Deriving it from the list
 * would be wrong twice over: the list is paginated, so it would only count the
 * first page, and the bell appears on pages that never load a list at all.
 */
@Injectable({ providedIn: 'root' })
export class NotificationService {
  private readonly http = inject(HttpClient);

  private readonly unreadCount = signal(0);

  /** What the bell shows. Read-only to everything outside this service. */
  readonly unread = this.unreadCount.asReadonly();

  list(page = 0, size = 20): Observable<PageResponse<CustomerNotification>> {
    return this.http.get<PageResponse<CustomerNotification>>(NOTIFICATIONS.list, {
      params: { page, size },
    });
  }

  /**
   * Refresh the badge.
   *
   * Errors are swallowed to zero rather than surfaced. An unread count is
   * decoration: a signed-out visitor gets a 401 here on every page, and
   * showing them an error about notifications they cannot have would be
   * noise. The list page reports its own failures, where they are actionable.
   */
  refreshUnread(): void {
    this.http.get<UnreadCount>(NOTIFICATIONS.unreadCount).subscribe({
      next: (result) => this.unreadCount.set(result.unread),
      error: () => this.unreadCount.set(0),
    });
  }

  /**
   * Mark one read, then re-read the count.
   *
   * RE-READ RATHER THAN DECREMENT. The server answers `marked: 0` for an
   * already-read notification, a foreign one and an unknown one alike — so
   * subtracting one locally would drift from the truth on any of those, and
   * the drift would persist until a full page load.
   */
  markRead(id: string): Observable<Marked> {
    return this.http
      .put<Marked>(NOTIFICATIONS.markRead(id), {})
      .pipe(tap(() => this.refreshUnread()));
  }

  markAllRead(): Observable<Marked> {
    return this.http
      .put<Marked>(NOTIFICATIONS.markAllRead, {})
      .pipe(tap(() => this.refreshUnread()));
  }
}
