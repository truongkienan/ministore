import { Component, computed, input, output } from '@angular/core';

/**
 * The template's `.block-27` pager, driven from a PageResponse — TASK-124.
 *
 * THE TEMPLATE HARD-CODES FIVE PAGES plus `<` and `>`, with page 1 active as a
 * `<span>` rather than a link. That shape is kept — a `<span>` for the current
 * page is correct, not incidental: the current page is not a destination, and
 * an anchor to it would be a link that does nothing.
 *
 * PAGES ARE ZERO-BASED ON THE WIRE AND ONE-BASED ON SCREEN. PageResponse.page
 * is zero-based "matching Spring Data's Pageable", so the label is page + 1
 * while every emitted value is the index. Mixing those up shows a shopper
 * "page 0" or skips the first page entirely, and both look like an off-by-one
 * nobody can quite locate.
 *
 * A WINDOW RATHER THAN EVERY PAGE. The template's five numbers are a
 * coincidence of its mock data; a real catalogue could have fifty, and fifty
 * numbers in a row is not navigation. This renders at most five around the
 * current page, so the control is the same width wherever the shopper is.
 */
@Component({
  selector: 'app-pagination',
  template: `
    @if (totalPages() > 1) {
      <div class="block-27">
        <ul>
          <li>
            @if (!first()) {
              <a href="#" (click)="go($event, page() - 1)" aria-label="Previous page">&lt;</a>
            } @else {
              <span aria-hidden="true">&lt;</span>
            }
          </li>

          @for (index of window(); track index) {
            <li [class.active]="index === page()">
              @if (index === page()) {
                <span [attr.aria-current]="'page'">{{ index + 1 }}</span>
              } @else {
                <a href="#" (click)="go($event, index)">{{ index + 1 }}</a>
              }
            </li>
          }

          <li>
            @if (!last()) {
              <a href="#" (click)="go($event, page() + 1)" aria-label="Next page">&gt;</a>
            } @else {
              <span aria-hidden="true">&gt;</span>
            }
          </li>
        </ul>
      </div>
    }
  `,
})
export class Pagination {
  /** Zero-based, as PageResponse reports it. */
  readonly page = input.required<number>();
  readonly totalPages = input.required<number>();
  readonly first = input.required<boolean>();
  readonly last = input.required<boolean>();

  /** Emits a zero-based page index. */
  readonly pageChange = output<number>();

  private static readonly WINDOW = 5;

  /**
   * Up to five page indices centred on the current one, clamped at both ends
   * so the control does not shrink near the first or last page.
   */
  protected readonly window = computed(() => {
    const total = this.totalPages();
    const span = Math.min(Pagination.WINDOW, total);
    const start = Math.max(0, Math.min(this.page() - Math.floor(span / 2), total - span));

    return Array.from({ length: span }, (_, offset) => start + offset);
  });

  /**
   * The template's pager is built from `href="#"`, so preventDefault is what
   * keeps a '#' out of the URL and the page from jumping to the top — which
   * on a shop page would scroll away from the grid the shopper is paging
   * through.
   */
  protected go(event: Event, index: number): void {
    event.preventDefault();
    this.pageChange.emit(index);
  }
}
