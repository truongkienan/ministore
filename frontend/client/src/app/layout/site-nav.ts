import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterLinkActive } from '@angular/router';
import { filter } from 'rxjs';
import { NotificationService } from '../core/notification.service';
import { CartService } from '../core/cart.service';

/**
 * The storefront navigation — TASK-120, and where Q-010's deferred work came
 * due.
 *
 * The template drives two things here with Bootstrap's JavaScript, both via
 * `data-toggle`: the mobile menu (`collapse`) and the Shop dropdown
 * (`dropdown`). Q-010 dropped jQuery and Bootstrap's JS, so both become
 * Angular state — which is what that decision was betting would be cheap, and
 * this component is the evidence either way. TASK-137 made the same bet for the
 * dashboard's sidenav and v11.15 records it paying off.
 *
 * `show` AND `collapse` ARE BOOTSTRAP 4's OWN CLASSES, applied here by Angular
 * rather than by its plugin. Using the framework's class names rather than
 * custom ones means the menu inherits the template's styling and positioning
 * exactly, which is the whole reason Q-010 kept the stylesheet.
 *
 * ---------------------------------------------------------------------------
 * ROUTING ARRIVED IN TASK-121, and it brought a defect that did not exist
 * before it.
 *
 * The template reloaded the whole document on every click, which reset the
 * collapse and the dropdown for free. A single-page application resets
 * nothing, so an open mobile menu stays open ON TOP OF the page the user just
 * navigated to — a regression introduced BY the fix, which is the shape of
 * defect worth naming rather than just patching.
 *
 * CLOSING ON NavigationEnd RATHER THAN ON EACH LINK'S CLICK IS DELIBERATE. A
 * click handler per link covers only clicks: the browser's back button and any
 * programmatic navigation fire no click at all, and each new link added later
 * would need to remember the handler. One subscription covers every way the
 * URL can change, including the ones that do not exist yet.
 *
 * THE DROPDOWN MENU IS NOW ALWAYS IN THE DOM, hidden by CSS, where TASK-120
 * had it behind an @if. That is Bootstrap's own model — `.dropdown-menu` is
 * `display: none` and `.dropdown-menu.show` is `display: block`, both verified
 * present in the compiled bundle — and it is REQUIRED for the active state:
 * RouterLinkActive decides by inspecting the RouterLinks beneath it, so links
 * that only exist while the menu is open cannot mark the parent active while
 * it is closed. Two of TASK-120's tests changed from "the element is absent"
 * to "the element is present without `show`" because of this, and both were
 * right before and are right now.
 *
 * WHAT THE ACTIVE STATE DOES AND DOES NOT COVER. The template hard-codes
 * `active` per page, and it marks the Shop dropdown on all five of its
 * shop-family pages: shop, cart, checkout, wishlist and product-single. Four
 * of those are dropdown destinations, so RouterLinkActive marks them. The
 * fifth, /product/:slug, is NOT marked, because the navigation contains no
 * link to a specific product for it to match — see the "Single Product" item
 * below. TASK-125 builds product detail and can decide whether that matters.
 */
@Component({
  selector: 'app-site-nav',
  imports: [RouterLink, RouterLinkActive],
  templateUrl: './site-nav.html',
})
export class SiteNav {
  private readonly router = inject(Router);

  /**
   * The cart badge — TASK-126, replacing the template's hard-coded [0].
   *
   * A signal straight off the shared service, so adding from the product page
   * moves this number with no event, no subscription and no re-read here. The
   * badge survives a reload because cart-restore.ts loads the cart during
   * startup; before that it reads 0, which is the right answer for "not known
   * yet" as well as for "empty".
   */
  protected readonly cartQuantity = inject(CartService).totalQuantity;

  /**
   * TASK-132. The unread badge, straight off the shared service for the same
   * reason the cart count is: marking one read on the notifications page must
   * move this without the nav knowing anything happened.
   */
  protected readonly unreadNotifications = inject(NotificationService).unread;

  /** Replaces Bootstrap's collapse plugin on the mobile menu. */
  protected readonly menuOpen = signal(false);

  /** Replaces Bootstrap's dropdown plugin on the Shop menu. */
  protected readonly shopOpen = signal(false);

  constructor() {
    /*
     * takeUntilDestroyed() with no explicit DestroyRef must be called in an
     * injection context, and a constructor is one. Called from a method
     * instead it throws, which is the kind of thing that only shows up once
     * the component is used somewhere real.
     */
    this.router.events
      .pipe(
        filter((event) => event instanceof NavigationEnd),
        takeUntilDestroyed(),
      )
      .subscribe(() => {
        this.menuOpen.set(false);
        this.shopOpen.set(false);
      });
  }

  protected toggleMenu(): void {
    this.menuOpen.update((open) => !open);
  }

  protected toggleShop(): void {
    this.shopOpen.update((open) => !open);
  }

  /**
   * Closes the dropdown when anything outside it is clicked.
   *
   * Bootstrap's plugin did this for free. Without it the menu stays open until
   * its own trigger is pressed again, which reads as a bug the first time a
   * user clicks elsewhere and it lingers.
   *
   * The mobile menu is deliberately NOT closed this way: a collapse is opened
   * deliberately and closed deliberately, and dismissing it on any stray tap
   * would fight the user on a small screen. Navigation closes both, because
   * that is a different event with a different answer.
   */
  protected closeShop(): void {
    this.shopOpen.set(false);
  }
}
