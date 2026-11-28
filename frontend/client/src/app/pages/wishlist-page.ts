import { Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { WishlistService } from '../core/wishlist.service';
import { WishlistLine, WishlistResponse } from '../core/wishlist.types';
import { formatPrice } from '../core/money';
import { messageFor } from '../core/api-error';
import { ScrollReveal } from '../shared/scroll-reveal';

/** The template's own photography, as every other page uses. */
const FALLBACK_IMAGE = 'images/product-1.jpg';

/**
 * The wishlist — TASK-127.
 *
 * TWO OF THE TEMPLATE'S SIX COLUMNS HAVE NOTHING TO PUT IN THEM. wishlist.html
 * copies the cart's table verbatim, Quantity and Total included, but a wishlist
 * line carries NO QUANTITY — the server's own words: "a wishlist records that
 * something is wanted, not how much. The quantity is chosen when it moves to
 * the cart, where 1 is the default." With no quantity there is no total
 * either, so both columns are replaced by the one control the template does
 * not supply at all: move-to-cart. (It has zero add-to-cart markup anywhere.)
 *
 * MOVING ALWAYS MOVES ONE. The endpoint defaults to it with the body omitted —
 * "a bare POST moves one, which is the common case" — and a shopper choosing
 * quantities belongs on the cart page, where they can see what it costs.
 * Verified live that an explicit `{"quantity":4}` works, so offering a picker
 * later needs no backend change.
 *
 * NEITHER REMOVE NOR MOVE IS IDEMPOTENT — probed: both answer **404** for an
 * item that is already gone. So a double-click, or a list made stale in
 * another tab, would otherwise show an error about something the shopper can
 * see is absent. A 404 is treated as "the list moved on" and triggers a
 * re-read instead; every other failure is reported.
 *
 * `wishlistId` IS NULL UNTIL THE FIRST SAVE — verified live — so nothing here
 * keys off it. `name` is read rather than hard-coded: it is constant today but
 * carried "because the schema supports named lists".
 *
 * UNAVAILABLE LINES ARE SHOWN, NOT HIDDEN. `purchasable: false` means the
 * product was archived after it was saved, and the server returns it
 * deliberately — "a shopper should see what they saved and be told it is
 * unavailable, not have it silently disappear." So the row stays and only the
 * move button is disabled.
 */
@Component({
  selector: 'app-wishlist-page',
  imports: [RouterLink, ScrollReveal],
  templateUrl: './wishlist-page.html',
})
export class WishlistPage {
  private readonly wishlist = inject(WishlistService);

  protected readonly loading = signal(true);
  protected readonly busyVariant = signal<string | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  protected readonly current = signal<WishlistResponse | null>(null);

  protected readonly title = computed(() => this.current()?.name ?? 'My wishlist');
  protected readonly lines = computed<readonly WishlistLine[]>(() => this.current()?.lines ?? []);
  protected readonly unknown = computed<readonly string[]>(
    () => this.current()?.unknownVariantIds ?? [],
  );

  /**
   * Empty means no lines AND no unknown ids — the cart's rule, for the cart's
   * reason: a list holding only deleted products would otherwise read as empty
   * while the server still has rows in it.
   */
  protected readonly isEmpty = computed(
    () => this.lines().length === 0 && this.unknown().length === 0,
  );

  constructor() {
    this.error.set(null);
    this.reload();
  }

  /**
   * Re-reads the list.
   *
   * It does NOT clear the error or raise the full-page loading state once
   * there is something to show — both lessons from v11.35, where clearing the
   * banner wiped the message explaining a refusal and raising `loading` took
   * that banner out of the DOM entirely.
   */
  protected reload(): void {
    if (this.current() === null) {
      this.loading.set(true);
    }

    this.wishlist.load().subscribe({
      next: (list) => {
        this.current.set(list);
        this.loading.set(false);
      },
      error: (error: unknown) => {
        this.loading.set(false);
        this.error.set(this.messageOf(error));
      },
    });
  }

  protected priceOf(line: WishlistLine): string {
    return formatPrice(Number(line.unitPrice), line.currency);
  }

  /** Empty string, not null, in this response — the cart's sentinel. */
  protected imageOf(line: WishlistLine): string {
    return line.imageUrl === '' ? FALLBACK_IMAGE : line.imageUrl;
  }

  protected savedOn(line: WishlistLine): string {
    return new Date(line.savedAt).toLocaleDateString();
  }

  protected remove(variantId: string): void {
    this.busyVariant.set(variantId);
    this.error.set(null);
    this.notice.set(null);

    this.wishlist.remove(variantId).subscribe({
      next: (list) => {
        this.current.set(list);
        this.busyVariant.set(null);
      },
      error: (error: unknown) => this.handleWriteFailure(error),
    });
  }

  protected moveToCart(line: WishlistLine): void {
    this.busyVariant.set(line.variantId);
    this.error.set(null);
    this.notice.set(null);

    this.wishlist.moveToCart(line.variantId).subscribe({
      next: (list) => {
        this.current.set(list);
        this.busyVariant.set(null);
        this.notice.set(`${line.productName} is in your cart.`);
      },
      error: (error: unknown) => this.handleWriteFailure(error),
    });
  }

  /**
   * A 404 MEANS THE LIST MOVED ON, NOT THAT SOMETHING WENT WRONG.
   *
   * Neither endpoint is idempotent — probed, both 404 for an item already
   * gone — so the realistic causes are a double-click or another tab. Showing
   * "Wishlist item not found" for a row the shopper is watching disappear
   * would be technically accurate and useless. A re-read puts the page back in
   * step silently; anything else is a real failure and is reported.
   */
  private handleWriteFailure(error: unknown): void {
    this.busyVariant.set(null);

    if (error instanceof HttpErrorResponse && error.status === 404) {
      this.reload();
      return;
    }

    this.error.set(this.messageOf(error));
  }

  private messageOf(error: unknown): string {
    return error instanceof HttpErrorResponse
      ? messageFor(error)
      : 'Something went wrong. Please try again.';
  }
}
