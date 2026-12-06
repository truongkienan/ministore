import { Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { AddressService } from '../core/address.service';
import { CustomerAddress, Province, Ward } from '../core/address.types';
import { CartService } from '../core/cart.service';
import { CartResponse } from '../core/cart.types';
import {
  CheckoutService,
  PAYPAL_AVAILABLE,
  newIdempotencyKey,
} from '../core/checkout.service';
import { CheckoutQuote, OrderResponse, PaymentMethod } from '../core/checkout.types';
import { PaymentService } from '../core/payment.service';
import { PayPalReturnPage } from './paypal-return-page';
import { formatPrice } from '../core/money';
import { codeFor, messageFor } from '../core/api-error';
import { ScrollReveal } from '../shared/scroll-reveal';

/**
 * Which control each rejection belongs to.
 *
 * THE EIGHT CODES ARE 409s, NOT 400s — probed — so a page branching on the
 * status cannot tell them from any other conflict, and `fieldErrors` is absent
 * on all of them. The code is the only signal, which is why this map exists.
 *
 * MOST OF THEM BELONG TO THE CART, NOT TO THIS FORM. `PRICE_CHANGED`,
 * `INSUFFICIENT_STOCK`, `ITEM_NOT_PURCHASABLE`, `CART_EMPTY`,
 * `CART_HAS_UNKNOWN_ITEMS` and `CURRENCY_MISMATCH` are all things the shopper
 * fixes by going back to the cart — so those send them there rather than
 * showing an error beside a field they cannot correct.
 */
const SENDS_BACK_TO_CART: ReadonlySet<string> = new Set([
  'CART_EMPTY',
  'CART_HAS_UNKNOWN_ITEMS',
  'ITEM_NOT_PURCHASABLE',
  'CURRENCY_MISMATCH',
  'PRICE_CHANGED',
  'INSUFFICIENT_STOCK',
]);

/**
 * Checkout — TASK-128.
 *
 * THE CASCADE IS THREE DEEP, NOT FOUR. The description asks for "country,
 * province, district, and ward" but the DISTRICT TIER NO LONGER EXISTS —
 * Vietnam's 2025 reform abolished it and address-service's V2 dropped the
 * table (v7.2). There is no endpoint for it and no column to store it.
 *
 * AND IT IS NEARLY EMPTY: TASK-053 is still blocked on the published CSVs, so
 * the dev fixture offers one country, two provinces and wards whose `type` is
 * literally "DEV-FIXTURE".
 *
 * PAYPAL IS RENDERED AND DISABLED. order-service would accept it, but
 * payment-service can only do Cash on Delivery while Q-007 gates TASK-104, so
 * a PayPal order would wait for a `PaymentSucceeded` nothing can emit.
 * TASK-129 enables the control by deleting an attribute.
 *
 * NOTHING THAT AFFECTS THE PRICE IS SENT. `CheckoutRequest` is
 * {addressId, paymentMethod, expectedPrices} — no quantities, no totals, no
 * currency — so "compute all totals server-side so a tampered client cannot
 * change the price" holds by the shape of the request, not by a check here.
 * The expected prices exist only to be compared, and a disagreement is
 * PRICE_CHANGED.
 *
 * THE IDEMPOTENCY KEY IS MINTED ONCE PER ATTEMPT AND REUSED. A retry with the
 * same key returns 200 and the SAME order — probed — so a double-tap cannot
 * create two. Minting per click would defeat the entire mechanism.
 */
@Component({
  selector: 'app-checkout-page',
  imports: [ReactiveFormsModule, RouterLink, ScrollReveal],
  templateUrl: './checkout-page.html',
})
export class CheckoutPage {
  private readonly addresses = inject(AddressService);
  private readonly checkout = inject(CheckoutService);
  private readonly cart = inject(CartService);
  private readonly router = inject(Router);
  private readonly payments = inject(PaymentService);
  private readonly fb = inject(FormBuilder);

  protected readonly paypalAvailable = PAYPAL_AVAILABLE;

  protected readonly loading = signal(true);
  protected readonly placing = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly cartProblem = signal<string | null>(null);

  protected readonly saved = signal<readonly CustomerAddress[]>([]);
  protected readonly currentCart = signal<CartResponse | null>(null);
  protected readonly quote = signal<CheckoutQuote | null>(null);
  protected readonly placed = signal<OrderResponse | null>(null);

  protected readonly chosenAddressId = signal<string | null>(null);
  protected readonly method = signal<PaymentMethod>('COD');
  protected readonly addingAddress = signal(false);

  /** Hierarchy, loaded as the shopper descends it. */
  protected readonly provinces = signal<readonly Province[]>([]);
  protected readonly wards = signal<readonly Ward[]>([]);

  /**
   * One key per visit to this page, reused for every attempt.
   *
   * Minted here rather than per click: that is the whole point of the header.
   * Probed — the same key returns 200 with the original order, a fresh one
   * would create a second.
   */
  private readonly idempotencyKey = newIdempotencyKey();

  protected readonly form = this.fb.nonNullable.group({
    recipientName: ['', [Validators.required, Validators.maxLength(150)]],
    /** The server's own pattern, mirrored so the shopper is told before the round trip. */
    phone: ['', [Validators.required, Validators.pattern(/^(\+84|0)[0-9]{9}$/)]],
    line1: ['', [Validators.required, Validators.maxLength(255)]],
    countryCode: ['', [Validators.required]],
    provinceCode: ['', [Validators.required]],
    wardCode: ['', [Validators.required]],
  });

  protected readonly cartLines = computed(() => this.currentCart()?.lines ?? []);
  protected readonly hasCart = computed(() => this.cartLines().length > 0);
  protected readonly selected = computed<CustomerAddress | null>(() => {
    const id = this.chosenAddressId();
    return this.saved().find((address) => address.id === id) ?? null;
  });

  constructor() {
    this.load();
  }

  private load(): void {
    this.loading.set(true);

    this.cart.load().subscribe({
      next: (cart) => {
        this.currentCart.set(cart);
        this.loadAddresses();
      },
      error: (error: unknown) => {
        this.loading.set(false);
        this.error.set(this.messageOf(error));
      },
    });
  }

  private loadAddresses(): void {
    this.addresses.myAddresses().subscribe({
      next: (list) => {
        this.saved.set(list);
        /* Default first, so a returning shopper needs no choice at all. */
        const preferred = list.find((address) => address.isDefault) ?? list[0];
        this.chosenAddressId.set(preferred?.id ?? null);
        this.loading.set(false);

        if (preferred !== undefined) {
          this.refreshQuote();
          return;
        }

        /*
         * A SHOPPER WITH NO SAVED ADDRESS NEEDS THE HIERARCHY LOADED, and the
         * first version only set `addingAddress` — which opened the form and
         * left every dropdown empty with no way to fill it, because nothing
         * had fetched the countries. The form rendered, nothing errored, and
         * the cascade simply could not start.
         *
         * Found by a test asserting the POST body's code types, which could
         * never reach a POST at all: the form was permanently invalid. The
         * earlier tests had flushed a countries request that was never made,
         * so the no-op looked like it worked.
         */
        this.startNewAddress();
      },
      error: (error: unknown) => {
        this.loading.set(false);
        this.error.set(this.messageOf(error));
      },
    });
  }

  /**
   * Re-prices through the server.
   *
   * THIS IS THE "server-side total confirmation before submission" the task
   * asks for, and it is a real call rather than a local sum: the quote's
   * amounts are computed only from catalog's prices, and `CheckoutValidationService`
   * is "the one place a checkout is priced" (v9.7).
   */
  protected refreshQuote(): void {
    const addressId = this.chosenAddressId();
    if (addressId === null || !this.hasCart()) {
      this.quote.set(null);
      return;
    }

    this.error.set(null);
    this.cartProblem.set(null);

    this.checkout
      .preview({
        addressId,
        paymentMethod: this.method(),
        expectedPrices: CheckoutService.expectedPricesFrom(this.cartLines()),
      })
      .subscribe({
        next: (quote) => this.quote.set(quote),
        error: (error: unknown) => {
          this.quote.set(null);
          this.report(error);
        },
      });
  }

  protected chooseAddress(id: string): void {
    this.chosenAddressId.set(id);
    this.addingAddress.set(false);
    this.refreshQuote();
  }

  protected chooseMethod(method: PaymentMethod): void {
    this.method.set(method);
    this.refreshQuote();
  }

  protected startNewAddress(): void {
    this.addingAddress.set(true);
    this.error.set(null);

    this.addresses.countries().subscribe({
      next: (countries) => {
        /* One country in practice, so it is preselected rather than asked. */
        if (countries.length === 1) {
          this.form.patchValue({ countryCode: countries[0].code });
          this.onCountry(countries[0].code);
        }
      },
      error: (error: unknown) => this.error.set(this.messageOf(error)),
    });
  }

  protected onCountry(code: string): void {
    this.form.patchValue({ provinceCode: '', wardCode: '' });
    this.wards.set([]);
    this.provinces.set([]);
    if (code === '') {
      return;
    }

    this.addresses.provinces(code).subscribe({
      next: (list) => this.provinces.set(list),
      error: (error: unknown) => this.error.set(this.messageOf(error)),
    });
  }

  protected onProvince(code: string): void {
    this.form.patchValue({ wardCode: '' });
    this.wards.set([]);
    if (code === '') {
      return;
    }

    this.addresses.wards(code).subscribe({
      next: (list) => this.wards.set(list),
      error: (error: unknown) => this.error.set(this.messageOf(error)),
    });
  }

  /**
   * Saves a new address.
   *
   * THE CODES ARE PARSED TO NUMBERS. The list endpoints hand out canonical
   * zero-padded STRINGS ("01") and `AddressRequest` declares them Integer. The
   * request would accept either, but sending what the field declares avoids
   * leaning on Jackson's coercion.
   */
  protected saveAddress(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }

    const value = this.form.getRawValue();
    this.error.set(null);

    this.addresses
      .create({
        recipientName: value.recipientName,
        phone: value.phone,
        line1: value.line1,
        wardCode: Number.parseInt(value.wardCode, 10),
        provinceCode: Number.parseInt(value.provinceCode, 10),
        countryCode: value.countryCode,
        isDefault: this.saved().length === 0,
      })
      .subscribe({
        next: (address) => {
          this.saved.update((list) => [...list, address]);
          this.chosenAddressId.set(address.id);
          this.addingAddress.set(false);
          this.form.reset();
          this.refreshQuote();
        },
        error: (error: unknown) => this.report(error),
      });
  }

  /**
   * Places the order.
   *
   * THE SAME KEY EVERY TIME, so a double-tap returns the original order with a
   * 200 rather than creating a second. `placeOrder` treats both 201 and 200 as
   * success, which is what the server intends: "the body is identical either
   * way — the original order."
   */
  protected placeOrder(): void {
    const addressId = this.chosenAddressId();
    if (addressId === null || this.placing() || !this.hasCart()) {
      return;
    }

    this.placing.set(true);
    this.error.set(null);
    this.cartProblem.set(null);

    this.checkout
      .placeOrder(this.idempotencyKey, {
        addressId,
        paymentMethod: this.method(),
        expectedPrices: CheckoutService.expectedPricesFrom(this.cartLines()),
      })
      .subscribe({
        next: (order) => {
          if (this.method() === 'PAYPAL') {
            this.sendToPayPal(order.id);
            return;
          }
          this.placing.set(false);
          this.placed.set(order);
        },
        error: (error: unknown) => {
          this.placing.set(false);
          this.report(error);
        },
      });
  }

  /**
   * Hand the shopper over to PayPal — TASK-129.
   *
   * THE ORDER ALREADY EXISTS by this point, and that ordering is deliberate.
   * Creating it on the way BACK would lose every abandoned payment, and a
   * shopper who paid and then lost their connection would have been charged
   * for an order that was never recorded. An unpaid order is recoverable; a
   * payment with no order is not.
   *
   * The id is parked in `sessionStorage` because the return page cannot trust
   * PayPal's `?token=` parameter: a crafted link would otherwise make a
   * signed-in shopper capture somebody else's order. The server checks
   * ownership regardless, so the worst case is a refusal — but not sending
   * the wrong id is better than being refused.
   *
   * `placing` is deliberately NOT cleared: the browser is about to leave, and
   * re-enabling the button would invite a second order in the moment before
   * it does.
   */
  private sendToPayPal(orderId: string): void {
    sessionStorage.setItem(PayPalReturnPage.ORDER_KEY, orderId);

    this.payments.createApproval(orderId).subscribe({
      next: (approval) => {
        /*
         * A FULL PAGE NAVIGATION, not router.navigate: the destination is
         * PayPal's own domain, so Angular's router cannot reach it.
         */
        window.location.href = approval.approvalUrl;
      },
      error: (error: unknown) => {
        /*
         * The order exists and is unpaid. Saying so matters more than the
         * cause: the shopper has not been charged, and the order page lets
         * them try again.
         */
        this.placing.set(false);
        sessionStorage.removeItem(PayPalReturnPage.ORDER_KEY);
        this.report(error);
      },
    });
  }

  protected money(amount: string, currency: string): string {
    return formatPrice(Number(amount), currency);
  }

  protected message(name: keyof typeof this.form.controls): string | null {
    const control = this.form.get(name as string);
    if (control === null || control.valid || !(control.touched || control.dirty)) {
      return null;
    }
    if (control.errors?.['pattern'] !== undefined) {
      return 'Enter a Vietnamese number, 0xxxxxxxxx or +84xxxxxxxxx.';
    }
    return 'This is required.';
  }

  protected toCart(): void {
    void this.router.navigate(['/cart']);
  }

  /**
   * Routes a rejection to where the shopper can act on it.
   *
   * SIX OF THE EIGHT CODES ARE CART PROBLEMS, not form problems — a changed
   * price or insufficient stock is fixed by going back, not by editing an
   * address. Showing them beside a field the shopper cannot correct would be
   * the kind of accurate-and-useless message this project keeps avoiding.
   */
  private report(error: unknown): void {
    const code = error instanceof HttpErrorResponse ? codeFor(error) : null;

    if (code !== null && SENDS_BACK_TO_CART.has(code)) {
      this.cartProblem.set(this.messageOf(error));
      this.quote.set(null);
      return;
    }

    if (code === 'NO_ADDRESS_ON_FILE') {
      this.addingAddress.set(true);
    }

    this.error.set(this.messageOf(error));
  }

  private messageOf(error: unknown): string {
    return error instanceof HttpErrorResponse
      ? messageFor(error)
      : 'Something went wrong. Please try again.';
  }
}
