import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { ScrollReveal } from '../shared/scroll-reveal';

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
 * THE `ftco-animate` CLASSES ON THE SOCIAL LIST WERE NOT INERT, AND THIS
 * COMMENT USED TO SAY THEY WERE — corrected by TASK-206, which is the kind of
 * mistake worth leaving on the record rather than quietly deleting.
 *
 * It read: "The class carries no styling of its own, so leaving it changes
 * nothing visually and keeps the hook where the markup expects it." The first
 * clause is false. `assets/scss/style.scss` line 1443 declares
 * `.ftco-animate { opacity: 0; visibility: hidden }` and it compiles straight
 * into the shipped bundle — so these three social links, and eleven other
 * elements across eight more pages, were INVISIBLE in production for four
 * tasks. The template revealed them with jQuery Waypoints adding animate.css
 * classes; Q-010 dropped jQuery and animate.css was never copied here at all.
 *
 * Nothing caught it because every spec asserts text through jsdom, which has no
 * concept of opacity, and because CLAUDE.md records that no page can be looked
 * at from this shell. The claim was plausible, never checked, and wrong — rule
 * 10's "verify before claiming" in one sentence.
 *
 * `ScrollReveal` now attaches to the class and reveals these on scroll, and
 * `styles.scss` scopes the hidden rule so a missing directive leaves content
 * visible rather than hiding it.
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
  imports: [RouterLink, ScrollReveal],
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
