import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';

/**
 * The storefront footer — TASK-120, routed by TASK-121.
 *
 * THREE THINGS IN THE TEMPLATE'S FOOTER COULD NOT BE COPIED VERBATIM.
 *
 * 1. IT CONTAINED AN INLINE SCRIPT:
 *    `<script>document.write(new Date().getFullYear());</script>`.
 *    Angular does not execute inline scripts in templates, so copying it
 *    would have rendered nothing where the year should be — and if it HAD
 *    run, `document.write` after page load replaces the entire document,
 *    blanking the page. It is an Angular expression now.
 *
 * 2. THE COLORLIB ATTRIBUTION IS A LICENCE CONDITION, NOT DECORATION. The
 *    template's own comment says "Link back to Colorlib can't be removed.
 *    Template is licensed under CC BY 3.0." CC BY requires attribution, so
 *    the link stays and the comment stays with it, so nobody tidies it away
 *    later without seeing why it is there.
 *
 * 3. `.mouse-icon` IS A SCROLL-TO-TOP that main.js animated with
 *    `$('html, body').animate({scrollTop: 0}, 500)`. Q-010 dropped jQuery, so
 *    it uses the platform's own smooth scrolling instead — which did not exist
 *    when this template was written in 2019 and is now the better answer.
 *
 * The `ftco-animate` classes on the social list are left in place but inert:
 * they are the scroll-reveal fade, which Q-010 assigned to be rebuilt and
 * which TASK-124 onwards owns. The class carries no styling of its own, so
 * leaving it changes nothing visually and keeps the hook where the markup
 * expects it.
 *
 * ---------------------------------------------------------------------------
 * TASK-121 CONVERTED FOUR OF THE FOOTER'S SIXTEEN LINKS AND LEFT TWELVE, and
 * which twelve is the interesting half.
 *
 * Four point at real routes: Shop, About and Contact Us in the Menu column,
 * and Contact in the Help column. Those are routerLinks now.
 *
 * THE COLORLIB LINK MUST NEVER BECOME A routerLink. It is external, and the
 * attribution is the licence condition described above — a routerLink would
 * route internally, leave the user on a 404, and break CC BY compliance while
 * looking like a working link. A test asserts it is still a plain href.
 *
 * FIVE HELP LINKS STAY href="#" DELIBERATELY: Shipping Information, Returns &
 * Exchange, Terms & Conditions, Privacy Policy and FAQs. No task in any phase
 * builds those pages and no service supplies their content, so inventing
 * routes would produce five links to placeholders nothing will ever replace.
 * A recorded gap of the same shape as `about` and `contact` — those at least
 * have template pages behind them.
 *
 * The three social links, the phone and the email are the template's own
 * placeholders, and the scroll-to-top is a button wearing an href. None is a
 * destination inside this app.
 */
@Component({
  selector: 'app-site-footer',
  imports: [RouterLink],
  templateUrl: './site-footer.html',
})
export class SiteFooter {
  /** Replaces the template's inline document.write. */
  protected readonly year = new Date().getFullYear();

  /**
   * Scroll to the top, replacing main.js's jQuery animation.
   *
   * `behavior: 'smooth'` is the platform equivalent of the 500 ms animate the
   * template used, and it respects `prefers-reduced-motion` without being
   * asked — which the jQuery version did not.
   */
  protected scrollToTop(): void {
    window.scrollTo({ top: 0, behavior: 'smooth' });
  }
}
