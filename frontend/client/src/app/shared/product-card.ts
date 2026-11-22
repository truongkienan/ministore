import { Component, computed, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { formatPrice } from '../core/money';
import { ShopProductCard } from '../core/shop.types';

/**
 * One product tile — TASK-124, and TASK-125 reuses it for related products.
 *
 * THE MARKUP IS THE TEMPLATE'S OWN, lifted from shop.html: `.product`,
 * `.img-prod`, `.status` for the discount badge, `.overlay`, `.text`,
 * `.pricing`, `.price-dc` for the struck-through price and `.price-sale` for
 * the current one.
 *
 * ALL THREE ACTION BUTTONS LINK TO THE PRODUCT PAGE, which is a deliberate
 * choice rather than a stub. The template gives every tile an add-to-cart, a
 * buy-now and a heart, and NONE of those is owned by this task — add-to-cart
 * and the cart badge are TASK-126, the wishlist is TASK-127, and TASK-125 puts
 * the real versions of all of them on the detail page. Routing them to
 * /product/:slug means nothing is dead, nothing the template shipped is
 * removed, and no later task's scope is pre-empted.
 *
 * `imageUrl` IS NULL IN PRACTICE, not just in theory — the one published
 * product in the development database has none. So the fallback is the normal
 * path rather than an edge case, and it uses one of the template's own twelve
 * product photographs rather than a grey box.
 *
 * `discountPercent` IS TESTED FOR null, NOT FOR TRUTHINESS. The server returns
 * null when there is no discount and computes the number when there is, so
 * `@if (discountPercent)` would hide a genuine 0% — which cannot occur today
 * but is one rounding change away.
 */
@Component({
  selector: 'app-product-card',
  imports: [RouterLink],
  template: `
    <div class="product">
      <a [routerLink]="['/product', product().slug]" class="img-prod">
        <img class="img-fluid" [src]="image()" [alt]="product().name" />
        @if (product().discountPercent !== null) {
          <span class="status">{{ product().discountPercent }}%</span>
        }
        <div class="overlay"></div>
      </a>

      <div class="text py-3 pb-4 px-3 text-center">
        <h3><a [routerLink]="['/product', product().slug]">{{ product().name }}</a></h3>

        <div class="d-flex">
          <div class="pricing">
            <p class="price">
              @if (product().compareAtPrice !== null) {
                <span class="mr-2 price-dc">{{ was() }}</span>
              }
              <span class="price-sale">{{ now() }}</span>
            </p>
          </div>
        </div>

        <!--
          Per unit, from the product's own unitCode. products.unit_code is NOT
          NULL with a foreign key (v11.21), so there is always one.
        -->
        <p class="mb-0"><small class="text-muted">per {{ product().unitCode }}</small></p>

        <div class="bottom-area d-flex px-3">
          <div class="m-auto d-flex">
            <a
              [routerLink]="['/product', product().slug]"
              class="add-to-cart d-flex justify-content-center align-items-center text-center"
              [attr.aria-label]="'View ' + product().name"
            >
              <span><i class="ion-ios-menu"></i></span>
            </a>
            <a
              [routerLink]="['/product', product().slug]"
              class="buy-now d-flex justify-content-center align-items-center mx-1"
              [attr.aria-label]="'Buy ' + product().name"
            >
              <span><i class="ion-ios-cart"></i></span>
            </a>
            <a
              [routerLink]="['/product', product().slug]"
              class="heart d-flex justify-content-center align-items-center"
              [attr.aria-label]="'Save ' + product().name"
            >
              <span><i class="ion-ios-heart"></i></span>
            </a>
          </div>
        </div>
      </div>
    </div>
  `,
})
export class ProductCard {
  readonly product = input.required<ShopProductCard>();

  /** The template's own photography stands in for a missing image. */
  protected readonly image = computed(() => this.product().imageUrl ?? 'images/product-1.jpg');

  protected readonly now = computed(() =>
    formatPrice(this.product().price, this.product().currency),
  );

  protected readonly was = computed(() =>
    formatPrice(this.product().compareAtPrice ?? 0, this.product().currency),
  );
}
