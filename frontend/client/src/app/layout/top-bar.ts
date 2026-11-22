import { Component, inject } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../core/auth.service';

/**
 * The contact strip above the navigation — TASK-120, with the account entry
 * added by TASK-123.
 *
 * The template's own name for it is nothing; it is an unnamed
 * `<div class="py-1 bg-primary">` repeated verbatim at the top of all ten
 * pages. Calling it a top bar gives it one.
 *
 * THE CONTACT CONTENT IS STILL THE TEMPLATE'S PLACEHOLDER — a phone number and
 * an email address that belong to nobody. They are left exactly as the
 * template had them rather than invented, because a made-up contact number on
 * a storefront is worse than an obviously fake one: the first looks real.
 * Whoever owns the shop's details replaces them.
 *
 * THE ACCOUNT ENTRY IS ADDITIVE, NOT A REPLACEMENT — TASK-123. The template
 * has no account menu anywhere, and this task has to put sign in, register and
 * sign out somewhere a shopper can click. The right-hand column was already
 * `text-lg-right` and already the conventional position for account links, so
 * the entry joins the template's "3-5 Business days delivery" message rather
 * than evicting it. Nothing the template shipped is removed.
 *
 * SIGN OUT IS A BUTTON, NOT A LINK, and that is not cosmetic. It performs an
 * action and changes state; an anchor promises navigation, is followed by
 * crawlers and prefetchers, and can be middle-clicked into a new tab where it
 * would silently end the session in the original. `.btn-link` keeps it looking
 * like the surrounding text.
 */
@Component({
  selector: 'app-top-bar',
  imports: [RouterLink],
  template: `
    <div class="py-1 bg-primary">
      <div class="container">
        <div class="row no-gutters d-flex align-items-start align-items-center px-md-0">
          <div class="col-lg-12 d-block">
            <div class="row d-flex">
              <div class="col-md pr-4 d-flex topper align-items-center">
                <div class="icon mr-2 d-flex justify-content-center align-items-center">
                  <span class="icon-phone2"></span>
                </div>
                <span class="text">+ 1235 2355 98</span>
              </div>

              <div class="col-md pr-4 d-flex topper align-items-center">
                <div class="icon mr-2 d-flex justify-content-center align-items-center">
                  <span class="icon-paper-plane"></span>
                </div>
                <span class="text">youremail&#64;email.com</span>
              </div>

              <div class="col-md-5 pr-4 d-flex topper align-items-center text-lg-right">
                <span class="text">3-5 Business days delivery &amp; Free Returns</span>

                <span class="text ml-auto">
                  @if (signedIn()) {
                    <a class="text-white" routerLink="/account">My account</a>
                    <span class="mx-2" aria-hidden="true">|</span>
                    <button type="button" class="btn btn-link p-0 text-white align-baseline" (click)="signOut()">
                      Sign out
                    </button>
                  } @else {
                    <a class="text-white" routerLink="/login">Sign in</a>
                    <span class="mx-2" aria-hidden="true">|</span>
                    <a class="text-white" routerLink="/register">Register</a>
                  }
                </span>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  `,
})
export class TopBar {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /** Drives which pair of entries renders. A signal, so it swaps on sign-in
   *  without this component knowing anything happened. */
  protected readonly signedIn = this.auth.isSignedIn;

  /**
   * Signs out and returns to the home page.
   *
   * HOME RATHER THAN /login. The shopper is leaving, not arriving — and the
   * storefront's signed-out state is a working shop, so dropping them on a
   * sign-in form would be a strange answer to "sign me out". It also matters
   * that they may be ON a guarded page: staying put would leave customerGuard
   * to bounce them to /login with a returnUrl pointing back at the page they
   * just signed out of.
   *
   * AuthService.logout() clears locally whether or not the revocation call
   * succeeds, so this navigation is never stranded on a half-signed-out state.
   */
  protected signOut(): void {
    this.auth.logout().subscribe({
      complete: () => void this.router.navigateByUrl('/'),
    });
  }
}
