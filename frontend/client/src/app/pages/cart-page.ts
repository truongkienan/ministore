import { Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Router, RouterLink } from '@angular/router';
import { CartService } from '../core/cart.service';
import { CartLine, CartResponse } from '../core/cart.types';
import { formatPrice } from '../core/money';
import { messageFor } from '../core/api-error';
import { ScrollReveal } from '../shared/scroll-reveal';

/** The server's own per-line ceiling, probed: CART_MAX_QUANTITY_PER_LINE:999. */
const MAX_PER_LINE = 999;

/** The template's own photography, as the shop tiles and product page use. */
const FALLBACK_IMAGE = 'images/product-1.jpg';

/**
 * The cart — TASK-126.
 *
 * FOUR PIECES OF THE TEMPLATE'S SIDEBAR ARE GONE, and each for the same
 * reason: nothing behind them. `architecture.md` defers both
 * `promotion-service` ("`orders.discount_amount` exists so the column need not
 * be added later, but nothing computes it yet") and `shipping-service`, and
 * `CartResponse` carries ONE total — no subtotal, no delivery, no discount.
 * So the Coupon Code form, the "Estimate shipping and tax" block, and the
 * Delivery and Discount total lines are removed rather than shown inert. The
 * coupon box is the sharper case: `architecture.md` names "coupon codes"
 * as precisely the reversal trigger for that deferred service, so building the
 * form would pre-empt an architectural decision from a frontend task.
 *
 * THE TWO WRITE ENDPOINTS MEAN OPPOSITE THINGS BY THE SAME NAME. `POST
 * /items` ADDS a quantity; `PATCH /items/{id}` SETS it. This page only ever
 * patches, so every number it sends is a total.
 *
 * AND THEY FAIL DIFFERENTLY UNDER THE SAME ERROR CODE — probed. `QUANTITY_LIMIT`
 * from a PATCH means nothing changed (the cart stayed at 2 when 1000 was
 * sent); from an ADD it means the line was CLAMPED to 999 first and the 400
 * came after. CartService reloads on the add path for exactly that reason.
 *
 * ZERO IS NEVER SENT. `@Min(1)` makes it a VALIDATION_FAILED, and the server's
 * comment explains the choice: "a client that computes its way to zero and
 * finds the line gone is harder to reason about than one told the value is
 * invalid." So the minus button stops at 1 and removal is the template's own
 * `.product-remove` column, which is what it is for.
 *
 * THERE ARE THREE STOCK STATES, NOT TWO. `sufficient` false is a warning;
 * `availabilityKnown` false means inventory could not be reached at all, and
 * the server returns the cart anyway on purpose — "a cart without stock
 * warnings is complete and correct, and the warning is advisory since stock is
 * enforced at checkout." Showing "out of stock" in that case would invent a
 * fact; showing nothing would hide one.
 *
 * `unknownVariantIds` IS A CART THAT IS NOT EMPTY AND SHOWS NOTHING. Those ids
 * appear in neither `lines` nor `total`, so a cart holding only archived
 * variants renders as empty while the server still has rows in it. The
 * server's comment quotes database-design.md: "the caller needs to know which
 * lines to drop", so the page offers to drop them rather than hiding them.
 *
 * MONEY IS NEVER PARSED. `unitPrice`, `lineTotal` and `total` are decimal
 * STRINGS, and that is deliberate on the server's side: turning "251.0000"
 * into a float to add it up reintroduces exactly the rounding the string
 * avoids. The server has already summed them.
 */
@Component({
  selector: 'app-cart-page',
  imports: [RouterLink, ScrollReveal],
  templateUrl: './cart-page.html',
})
export class CartPage {
  private readonly cart = inject(CartService);
  private readonly router = inject(Router);

  protected readonly max = MAX_PER_LINE;

  protected readonly loading = signal(true);
  protected readonly busyVariant = signal<string | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly current = signal<CartResponse | null>(null);

  protected readonly lines = computed<readonly CartLine[]>(() => this.current()?.lines ?? []);
  protected readonly unknown = computed<readonly string[]>(
    () => this.current()?.unknownVariantIds ?? [],
  );

  /**
   * Empty means no lines AND no unknown ids. A cart holding only archived
   * variants has `lines: []` with a non-empty `unknownVariantIds`, and calling
   * that "empty" would tell the shopper to go shopping while the server still
   * holds rows they cannot see.
   */
  protected readonly isEmpty = computed(
    () => this.lines().length === 0 && this.unknown().length === 0,
  );

  protected readonly totalQuantity = computed(() => this.current()?.totalQuantity ?? 0);

  /**
   * The one total the API offers, formatted in the cart's own currency.
   *
   * `currency` IS NULL FOR AN EMPTY CART — "it has no currency and accepts
   * anything" — so this is only ever read with lines present.
   */
  protected readonly total = computed(() => {
    const cart = this.current();
    if (cart === null || cart.currency === null) {
      return null;
    }
    return formatPrice(Number(cart.total), cart.currency);
  });

  /**
   * Whether any line is short.
   *
   * IT CARRIES NO availabilityKnown GUARD, AND A BREAK PROBE IS WHY. The first
   * version read `availabilityKnown() && …`, on the reasoning that an
   * unreachable inventory must not be reported as "out of stock". Removing
   * that guard failed NO test — because the TEMPLATE already prevents it:
   * `@if (!availabilityKnown())` precedes `@else if (hasStockWarning())`, so
   * this is never consulted while stock is unknown.
   *
   * The second time this exact redundancy has turned up — v11.33 records it in
   * the shop page's `isEmpty`. The branch order is the real mechanism and it
   * is the branch order that is tested.
   */
  protected readonly hasStockWarning = computed(() =>
    this.lines().some((line) => !line.sufficient),
  );

  protected readonly availabilityKnown = computed(
    () => this.current()?.availabilityKnown ?? true,
  );

  constructor() {
    this.initialLoad();
  }

  /**
   * Re-reads the cart.
   *
   * IT DOES NOT CLEAR THE ERROR BANNER, and that is deliberate after a test
   * caught the first version doing so. When a refused patch calls this to
   * resync, clearing the banner would wipe the very message explaining the
   * refusal — the error was set and then silently erased a line later, which
   * is the failure mode of looking like it works.
   *
   * Callers that mean to start clean clear it themselves; there are three, and
   * each says so at its call site.
   */
  protected reload(): void {
    /*
     * `loading` MEANS "NOTHING TO SHOW YET", NOT "RE-READING", and a test
     * caught the difference. The template's outermost branch is
     * `@if (loading())`, so setting it unconditionally took the whole body out
     * of the DOM on a recovery re-read — including the error banner that had
     * just been written to explain the refusal. The shopper would see the
     * message flash and the page blank to "Loading your cart…".
     *
     * With a cart already in hand, a re-read shows the slightly stale figures
     * for a tick instead, which is what every other shop does.
     */
    if (this.current() === null) {
      this.loading.set(true);
    }

    this.cart.load().subscribe({
      next: (cart) => {
        this.current.set(cart);
        this.loading.set(false);
      },
      error: (error: unknown) => {
        this.loading.set(false);
        this.error.set(this.messageOf(error));
      },
    });
  }

  /** The constructor's first read: nothing to preserve. */
  private initialLoad(): void {
    this.error.set(null);
    this.reload();
  }

  protected priceOf(line: CartLine): string {
    return formatPrice(Number(line.unitPrice), this.current()?.currency ?? 'USD');
  }

  protected lineTotalOf(line: CartLine): string {
    return formatPrice(Number(line.lineTotal), this.current()?.currency ?? 'USD');
  }

  /** Empty string, not null, in the cart response — unlike the shop card. */
  protected imageOf(line: CartLine): string {
    return line.imageUrl === '' ? FALLBACK_IMAGE : line.imageUrl;
  }

  protected step(line: CartLine, by: number): void {
    const next = line.quantity + by;
    if (next < 1 || next > MAX_PER_LINE) {
      return;
    }
    this.setQuantity(line, next);
  }

  protected onQuantityTyped(line: CartLine, raw: string): void {
    const parsed = Number.parseInt(raw, 10);

    /*
     * CLAMPED UPWARD, IGNORED DOWNWARD. A shopper who types 5000 means "as
     * many as I can have", and 999 is that, so it is sent. Anything below 1 or
     * unparseable sends NOTHING at all — falling back to 1 would quietly
     * reduce an order of twelve to one because a box was cleared mid-edit, and
     * sending 0 is a VALIDATION_FAILED by design.
     *
     * The box itself may briefly show what was typed; a `type="number"` input
     * clears to '' on letters anyway (v11.34), and the authority is the
     * quantity the server holds, which is unchanged.
     */
    if (!Number.isFinite(parsed) || parsed < 1) {
      return;
    }

    const next = Math.min(parsed, MAX_PER_LINE);
    if (next !== line.quantity) {
      this.setQuantity(line, next);
    }
  }

  private setQuantity(line: CartLine, quantity: number): void {
    this.busyVariant.set(line.variantId);
    this.error.set(null);

    this.cart.updateQuantity(line.variantId, quantity).subscribe({
      next: (cart) => {
        this.current.set(cart);
        this.busyVariant.set(null);
      },
      error: (error: unknown) => {
        this.busyVariant.set(null);
        this.error.set(this.messageOf(error));

        /*
         * RE-READ, AND MY FIRST VERSION DID NOT — the reasoning behind that
         * was too narrow and a test caught it.
         *
         * It is true that a QUANTITY_LIMIT patch changes nothing (probed: the
         * cart stays at 2 when 1000 is sent), so re-reading looked like a
         * wasted round trip. But QUANTITY_LIMIT cannot actually reach here —
         * the typed value is clamped to the ceiling before it is sent — and
         * the refusal that CAN happen is a 404 for a line removed elsewhere,
         * where the displayed cart is exactly the thing that is wrong.
         *
         * IT DOES NOT RESYNC THE TYPED BOX, and I claimed it did until a test
         * disagreed. `@for` tracks by variantId, so a fresh cart with the same
         * quantity reuses the row and `[value]="line.quantity"` binds an
         * unchanged 2 — Angular writes nothing, and the DOM keeps the 500 the
         * shopper typed. Left that way on purpose rather than chased: the
         * figures that matter, the line total and the item count, come from
         * the server and are correct, and a box still showing what someone
         * typed beside an error explaining it was not applied is clearer than
         * one that silently reverts their input.
         */
        this.reload();
      },
    });
  }

  protected remove(variantId: string): void {
    this.busyVariant.set(variantId);
    this.error.set(null);

    this.cart.remove(variantId).subscribe({
      next: (cart) => {
        this.current.set(cart);
        this.busyVariant.set(null);
      },
      error: (error: unknown) => {
        this.busyVariant.set(null);
        this.error.set(this.messageOf(error));
      },
    });
  }

  /**
   * Drops the lines the catalogue no longer has.
   *
   * Removed one at a time because there is no bulk endpoint, and sequentially
   * rather than in parallel: each DELETE returns the whole cart, so concurrent
   * calls would race to set `current` and the last response to arrive — not
   * the last sent — would win.
   */
  protected removeUnknown(): void {
    const ids = [...this.unknown()];
    if (ids.length === 0) {
      return;
    }

    this.error.set(null);
    const next = (index: number): void => {
      if (index >= ids.length) {
        this.reload();
        return;
      }
      this.busyVariant.set(ids[index]);
      this.cart.remove(ids[index]).subscribe({
        next: () => next(index + 1),
        error: (error: unknown) => {
          this.busyVariant.set(null);
          this.error.set(this.messageOf(error));
        },
      });
    };
    next(0);
  }

  protected clear(): void {
    this.error.set(null);
    this.cart.clear().subscribe({
      next: () => this.reload(), // error already cleared above
      error: (error: unknown) => this.error.set(this.messageOf(error)),
    });
  }

  protected toCheckout(): void {
    void this.router.navigate(['/checkout']);
  }

  /**
   * NO CODE-SPECIFIC WORDING, deliberately — the first version of this method
   * had a ternary whose two branches returned the same thing, which is worse
   * than no branch because it implies a distinction that is not there.
   *
   * The server's own messages are already the best available text and carry
   * facts this page does not have: QUANTITY_LIMIT names the actual ceiling
   * ("A single line is limited to 999 units."), and that number is
   * configurable, so restating it here would eventually be wrong.
   */
  private messageOf(error: unknown): string {
    return error instanceof HttpErrorResponse
      ? messageFor(error)
      : 'Something went wrong. Please try again.';
  }
}
