import { Component, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { CustomerNotification, NotificationService } from '../core/notification.service';

/**
 * The shopper's notification list — TASK-132.
 *
 * ---------------------------------------------------------------------------
 * READING THE LIST DOES NOT MARK ANYTHING READ.
 * ---------------------------------------------------------------------------
 * Opening the page could plausibly clear the badge, and it deliberately does
 * not. A shopper who glances at the list and navigates away has not read
 * anything, and silently clearing it means a notification they never took in
 * is gone from the one place that would have reminded them. Marking is always
 * something they did: one item, or all of them.
 *
 * ---------------------------------------------------------------------------
 * ONE PAGE, LOAD MORE, NO PAGER.
 * ---------------------------------------------------------------------------
 * Notifications are read newest-first and almost never navigated backwards,
 * so numbered pages would be furniture nobody uses. `loadMore` appends, which
 * also means marking something read does not reshuffle what is on screen.
 */
@Component({
  selector: 'app-notifications-page',
  imports: [DatePipe],
  template: `
    <section class="ftco-section">
      <div class="container">
        <div class="row justify-content-center mb-4">
          <div class="col-md-8 d-flex align-items-center justify-content-between">
            <h2 class="mb-0">Notifications</h2>
            @if (notifications.unread() > 0) {
              <button type="button" class="btn btn-primary py-2 px-3" (click)="markAll()">
                Mark all as read
              </button>
            }
          </div>
        </div>

        <div class="row justify-content-center">
          <div class="col-md-8">
            @if (error()) {
              <p class="alert alert-danger">{{ error() }}</p>
            }

            @if (loading() && items().length === 0) {
              <p>Loading your notifications…</p>
            } @else if (items().length === 0) {
              <p>
                You have no notifications yet. We will tell you here when your
                orders are confirmed, despatched and delivered.
              </p>
            } @else {
              <ul class="list-unstyled">
                @for (item of items(); track item.id) {
                  <li class="mb-4 pb-3 border-bottom" [class.text-muted]="item.read">
                    <div class="d-flex justify-content-between align-items-start">
                      <div>
                        <h5 class="mb-1">
                          @if (!item.read) {
                            <strong>{{ item.subject }}</strong>
                          } @else {
                            {{ item.subject }}
                          }
                        </h5>
                        <p class="mb-1">{{ item.body }}</p>
                        <small>{{ item.createdAt | date: 'medium' }}</small>
                      </div>

                      @if (!item.read) {
                        <button
                          type="button"
                          class="btn btn-sm btn-outline-primary ml-3"
                          (click)="markOne(item.id)"
                        >
                          Mark as read
                        </button>
                      }
                    </div>
                  </li>
                }
              </ul>

              @if (!last()) {
                <button
                  type="button"
                  class="btn btn-primary py-2 px-3"
                  [disabled]="loading()"
                  (click)="loadMore()"
                >
                  Load more
                </button>
              }
            }
          </div>
        </div>
      </div>
    </section>
  `,
})
export class NotificationsPage {
  protected readonly notifications = inject(NotificationService);

  protected readonly items = signal<readonly CustomerNotification[]>([]);
  protected readonly loading = signal(false);
  protected readonly last = signal(true);
  protected readonly error = signal<string | null>(null);

  private page = 0;

  constructor() {
    this.fetch();
    this.notifications.refreshUnread();
  }

  protected loadMore(): void {
    this.page += 1;
    this.fetch();
  }

  private fetch(): void {
    this.loading.set(true);
    this.error.set(null);

    this.notifications.list(this.page).subscribe({
      next: (page) => {
        this.loading.set(false);
        // APPEND, so "load more" does not replace what is already read.
        this.items.update((current) => [...current, ...page.content]);
        this.last.set(page.last);
      },
      error: () => {
        this.loading.set(false);
        this.error.set('We could not load your notifications. Please try again.');
      },
    });
  }

  /**
   * Mark one read, updating the row in place.
   *
   * The row is updated locally rather than re-fetching the page: a re-fetch
   * would discard everything `loadMore` has appended, and the only thing that
   * changed is one boolean. The BADGE is re-read from the server, because
   * that number is the one a stale local guess would get wrong.
   */
  protected markOne(id: string): void {
    this.notifications.markRead(id).subscribe({
      next: () =>
        this.items.update((current) =>
          current.map((item) => (item.id === id ? { ...item, read: true } : item)),
        ),
      error: () => this.error.set('We could not mark that as read. Please try again.'),
    });
  }

  protected markAll(): void {
    this.notifications.markAllRead().subscribe({
      next: () =>
        this.items.update((current) => current.map((item) => ({ ...item, read: true }))),
      error: () => this.error.set('We could not mark those as read. Please try again.'),
    });
  }
}
