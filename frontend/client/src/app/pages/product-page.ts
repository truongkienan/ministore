import { Component, computed, inject, input, signal } from '@angular/core';
import { HttpErrorResponse, httpResource } from '@angular/common/http';
import { Router, RouterLink } from '@angular/router';
import { SHOP } from '../core/api.config';
import { ProductImage, ProductVariant, ShopProduct } from '../core/shop.types';
import { CartService } from '../core/cart.service';
import { WishlistService } from '../core/wishlist.service';
import { SessionStore } from '../core/session.store';
import { formatPrice } from '../core/money';
import { messageFor } from '../core/api-error';
import { ScrollReveal } from '../shared/scroll-reveal';

/** The template's own fallback photography, as the shop tiles use. */
const FALLBACK_IMAGE = 'images/product-1.jpg';

/**
 * The product detail page — TASK-125.
 *
 * BOTH ACTIONS KEY ON THE VARIANT, NOT THE PRODUCT. `POST /cart/items` and
 * `POST /wishlist/items` each take a `variantId` declared @NotNull, so neither
 * button may fire before a variant is selected. The default variant is
 * preselected (`isDefault`), so in practice one always is — but a product with
 * no variants at all must disable both rather than send null.
 *
 * THE TWO BUTTONS HAVE DIFFERENT PRECONDITIONS, which is the asymmetry this
 * page exists to handle. Add-to-cart works for a GUEST: cart-service is
 * permitAll and identifies a guest cart by the X-Cart-Token header it mints.
 * Add-to-wishlist is **401 without a session** — probed — and there is no
 * guest wishlist or merge endpoint to fall back on, so an anonymous shopper is
 * sent to /login with a returnUrl pointing back at this page.
 *
 * THE GALLERY FILTERS BY VARIANT. ImageResponse.variantId is nullable: an
 * image belongs either to one variant or to the product as a whole. Showing
 * all of them would display the 1 kg photograph while "500 g" is selected, so
 * the gallery shows the selected variant's images plus the product-level ones.
 *
 * A MISSING OR UNPUBLISHED PRODUCT IS A 404, NOT A 403 — probed for missing
 * (RESOURCE_NOT_FOUND), and v11.21 records the unpublished case taking the
 * same path on purpose, because a 403 would confirm it exists. So this page
 * cannot distinguish the two and must not imply which it is.
 *
 * `images` AND `categories` ARE EMPTY for the one product in the development
 * database, so both empty paths are the normal paths here.
 */
@Component({
  selector: 'app-product-page',
  imports: [RouterLink, ScrollReveal],
  templateUrl: './product-page.html',
})
export class ProductPage {
  private readonly cart = inject(CartService);
  private readonly wishlist = inject(WishlistService);
  private readonly session = inject(SessionStore);
  private readonly router = inject(Router);

  /** From /product/:slug, bound by withComponentInputBinding. */
  readonly slug = input.required<string>();

  protected readonly product = httpResource<ShopProduct>(() => SHOP.product(this.slug()));

  /** Null until a shopper picks one; seeded from isDefault on arrival. */
  private readonly chosenVariantId = signal<string | null>(null);

  protected readonly quantity = signal(1);
  protected readonly notice = signal<string | null>(null);
  protected readonly actionError = signal<string | null>(null);
  protected readonly busy = signal(false);

  protected readonly signedIn = this.session.isSignedIn;
  protected readonly cartQuantity = this.cart.totalQuantity;

  protected readonly variants = computed<readonly ProductVariant[]>(
    () => this.product.value()?.variants ?? [],
  );

  /**
   * The selected variant.
   *
   * FALLS BACK TO `isDefault` AND THEN TO THE FIRST, rather than to null. The
   * resource arrives after the component, so there is no moment at which to
   * "set" the default imperatively without an effect — deriving it means the
   * selection is correct as soon as the data is, and a shopper who has chosen
   * nothing still has a valid variant to add.
   */
  protected readonly selected = computed<ProductVariant | null>(() => {
    const all = this.variants();
    if (all.length === 0) {
      return null;
    }

    const chosen = this.chosenVariantId();
    return (
      all.find((variant) => variant.id === chosen) ??
      all.find((variant) => variant.isDefault) ??
      all[0]
    );
  });

  /** Price follows the SELECTION, because price and currency are per variant. */
  protected readonly price = computed(() => {
    const variant = this.selected();
    return variant === null ? null : formatPrice(variant.price, variant.currency);
  });

  protected readonly wasPrice = computed(() => {
    const variant = this.selected();
    return variant === null || variant.compareAtPrice === null
      ? null
      : formatPrice(variant.compareAtPrice, variant.currency);
  });

  /**
   * The selected variant's images plus the product-level ones, ordered as the
   * server ordered them. Empty is the normal case in development.
   */
  protected readonly gallery = computed<readonly ProductImage[]>(() => {
    const all = this.product.value()?.images ?? [];
    const variantId = this.selected()?.id;

    return [...all]
      .filter((image) => image.variantId === null || image.variantId === variantId)
      .sort((a, b) => a.displayOrder - b.displayOrder);
  });

  protected readonly heroImage = computed(() => {
    const images = this.gallery();
    return (images.find((image) => image.isPrimary) ?? images[0])?.url ?? FALLBACK_IMAGE;
  });

  protected readonly notFound = computed(
    () => this.product.error() instanceof HttpErrorResponse &&
      (this.product.error() as HttpErrorResponse).status === 404,
  );

  protected readonly loadError = computed(() => {
    const error = this.product.error();
    if (error === undefined || this.notFound()) {
      return null;
    }
    return error instanceof HttpErrorResponse ? messageFor(error) : 'Something went wrong.';
  });

  protected choose(variantId: string): void {
    this.chosenVariantId.set(variantId);
    this.notice.set(null);
    this.actionError.set(null);
  }

  /**
   * Clamped at 1, and at the available stock when inventory told us.
   *
   * The template drove these buttons with jQuery — `parseInt($('#quantity')
   * .val())` in main.js — which Q-010 dropped. The fourth such rebuild, after
   * the mobile collapse, the Shop dropdown and the scroll-to-top.
   *
   * NO UPPER BOUND FROM THE DETAIL RESPONSE: ShopProductResponse carries no
   * stock figure at all, so this page cannot cap the quantity. The cart's
   * response does report `available`, and stock is enforced at checkout, so
   * the ceiling belongs to TASK-126 and TASK-128 rather than being guessed
   * here.
   */
  protected step(by: number): void {
    this.quantity.update((current) => Math.max(1, current + by));
  }

  protected setQuantity(raw: string): void {
    const parsed = Number.parseInt(raw, 10);
    this.quantity.set(Number.isFinite(parsed) && parsed >= 1 ? parsed : 1);
  }

  protected addToCart(): void {
    const variant = this.selected();
    if (variant === null || this.busy()) {
      return;
    }

    this.busy.set(true);
    this.notice.set(null);
    this.actionError.set(null);

    this.cart.add(variant.id, this.quantity()).subscribe({
      next: (cart) => {
        this.busy.set(false);
        this.notice.set(
          `Added to your cart — ${cart.totalQuantity} item${cart.totalQuantity === 1 ? '' : 's'} now.`,
        );
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.actionError.set(
          error instanceof HttpErrorResponse ? messageFor(error) : 'Something went wrong.',
        );
      },
    });
  }

  /**
   * Saves to the wishlist, or sends an anonymous shopper to sign in first.
   *
   * THE REDIRECT CARRIES A returnUrl BACK TO THIS PAGE, reusing exactly what
   * customerGuard and LoginPage already share — so the shopper lands back on
   * the product they were saving rather than on the home page having forgotten
   * the errand. Checked here rather than left to the 401, because the refresh
   * interceptor would otherwise try to repair a session that was never there.
   */
  protected addToWishlist(): void {
    const variant = this.selected();
    if (variant === null || this.busy()) {
      return;
    }

    if (!this.signedIn()) {
      void this.router.navigate(['/login'], {
        queryParams: { returnUrl: `/product/${this.slug()}` },
      });
      return;
    }

    this.busy.set(true);
    this.notice.set(null);
    this.actionError.set(null);

    this.wishlist.add(variant.id).subscribe({
      next: () => {
        this.busy.set(false);
        /* A duplicate save is a no-op server-side (v8.6), so "saved" is
         * always the truthful message — it is saved either way. */
        this.notice.set('Saved to your wishlist.');
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.actionError.set(
          error instanceof HttpErrorResponse ? messageFor(error) : 'Something went wrong.',
        );
      },
    });
  }

  protected imageOf(image: ProductImage): string {
    return image.url === '' ? FALLBACK_IMAGE : image.url;
  }
}
