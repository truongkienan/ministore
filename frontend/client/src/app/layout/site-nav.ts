import { Component, signal } from '@angular/core';

/**
 * The storefront navigation — TASK-120, and where Q-010's deferred work comes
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
 * STILL PLAIN `href`s, NOT `routerLink` — routing is TASK-121. A `routerLink`
 * pointing at a route that does not exist yet navigates nowhere, and worse, a
 * `routerLink` in a standalone component with no `RouterLink` in `imports`
 * compiles clean and silently does nothing at all. v11.15 records TASK-137
 * being caught by exactly that, so these stay as hrefs until there are routes
 * to point them at.
 */
@Component({
  selector: 'app-site-nav',
  templateUrl: './site-nav.html',
})
export class SiteNav {
  /** Replaces Bootstrap's collapse plugin on the mobile menu. */
  protected readonly menuOpen = signal(false);

  /** Replaces Bootstrap's dropdown plugin on the Shop menu. */
  protected readonly shopOpen = signal(false);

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
   * would fight the user on a small screen.
   */
  protected closeShop(): void {
    this.shopOpen.set(false);
  }
}
