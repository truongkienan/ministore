import { Component } from '@angular/core';

/**
 * The storefront footer — TASK-120.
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
 */
@Component({
  selector: 'app-site-footer',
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
