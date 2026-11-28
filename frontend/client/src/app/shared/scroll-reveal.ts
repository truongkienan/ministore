import { Directive, ElementRef, OnDestroy, inject } from '@angular/core';
import { DOCUMENT } from '@angular/common';

/**
 * The template's scroll-reveal fade, rebuilt without jQuery — TASK-206.
 *
 * ---------------------------------------------------------------------------
 * THIS FIXES A LIVE DEFECT, AND THAT IS THE REASON IT IS NOT OPTIONAL.
 * ---------------------------------------------------------------------------
 * `assets/scss/style.scss` line 1443 says `.ftco-animate { opacity: 0;
 * visibility: hidden; }` and it compiles into the shipped bundle — verified by
 * grepping the built stylesheet, which contains that one rule, nothing that
 * restores it, and ZERO occurrences of `fadeInUp`. The template revealed those
 * elements with jQuery Waypoints adding animate.css classes; Q-010 dropped
 * jQuery and `animate.css` was never copied into this app at all.
 *
 * So every element carrying the class has been invisible in production:
 * **fourteen of them across nine pages**, including BOTH halves of the product
 * page, the shop's product cards, the cart's table and totals, checkout's form
 * column, and the footer's social links.
 *
 * NOTHING CAUGHT IT FOR FOUR TASKS, and the three reasons are each worth
 * keeping. Every page spec asserts text through jsdom, which has no concept of
 * opacity, so "the heading renders" passed on an invisible heading. CLAUDE.md
 * records that the built-in browser cannot reach a dev server started from this
 * shell, so no page has ever actually been looked at. And `site-footer.ts`
 * stated the opposite in prose — "the class carries no styling of its own, so
 * leaving it changes nothing visually" — a claim nobody verified, which is the
 * failure rule 10 is about.
 *
 * ---------------------------------------------------------------------------
 * THE SELECTOR IS THE CLASS ITSELF, so no markup changes.
 * ---------------------------------------------------------------------------
 * Angular allows a class selector on a directive, so this attaches to every
 * existing `.ftco-animate` without editing fourteen call sites — and to ones
 * inside `@for`, like the shop page's cards, as they are created. Each
 * component that uses the class imports this, which is what makes the
 * attachment explicit rather than magic.
 *
 * ---------------------------------------------------------------------------
 * A FAILURE TO REVEAL MUST LEAVE CONTENT VISIBLE, NOT HIDDEN.
 * ---------------------------------------------------------------------------
 * The template's design has the worst possible failure mode: hidden is the CSS
 * default and visible requires a working mechanism, so anything that stops the
 * mechanism — a missing library, a disabled script, an unsupported API — hides
 * the page's content silently. That is precisely what happened.
 *
 * So `styles.scss` scopes the hidden rule to `html.ftco-reveal-active`, and
 * THIS DIRECTIVE adds that class — only once it has an IntersectionObserver in
 * hand and is therefore able to take it back off again. Without the directive
 * the class is never added, the hidden rule never matches, and the page renders
 * plainly. The animation is now the enhancement and visibility is the default,
 * which is the way round it should have been.
 */
@Directive({
  selector: '.ftco-animate',
})
export class ScrollReveal implements OnDestroy {
  private readonly host = inject(ElementRef<HTMLElement>);
  private readonly document = inject(DOCUMENT);

  private observer: IntersectionObserver | null = null;

  constructor() {
    const element = this.host.nativeElement as HTMLElement;

    /*
     * NO IntersectionObserver MEANS REVEAL NOW, not "wait and see".
     *
     * The API is everywhere a modern Angular app runs, so this branch is really
     * about test environments and odd embedded browsers — and in both, the
     * right answer is the content. Reaching for a scroll-listener fallback
     * would be more code for a case where doing nothing is correct.
     */
    if (typeof IntersectionObserver === 'undefined') {
      this.reveal(element);
      return;
    }

    /*
     * The class goes on <html>, which is what arms the hidden rule. Done here
     * rather than in an app initializer so that it can only ever be set by an
     * instance that is about to observe something: a document marked ready with
     * nothing watching it is the broken state this whole design avoids.
     */
    this.document.documentElement.classList.add('ftco-reveal-active');

    this.observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (entry.isIntersecting) {
            this.reveal(entry.target as HTMLElement);
            // Once revealed, stop watching. The template faded elements in on
            // the way down and never faded them back out, and re-hiding
            // something the reader has already seen is worse than no effect.
            this.observer?.unobserve(entry.target);
          }
        }
      },
      /*
       * A NEGATIVE BOTTOM MARGIN, so an element reveals slightly BEFORE it
       * reaches the viewport edge rather than as it crosses it. The template
       * used Waypoints' `offset: '95%'` for the same purpose. Without it the
       * fade starts exactly when the element appears and the reader watches it
       * happen, which draws attention to the effect instead of the content.
       *
       * threshold 0 rather than a fraction: a section taller than the viewport
       * can never be 10% visible all at once, and would stay hidden forever.
       * That is the kind of plausible-looking configuration that would have
       * reintroduced this very bug.
       */
      { rootMargin: '0px 0px -8% 0px', threshold: 0 },
    );

    this.observer.observe(element);
  }

  ngOnDestroy(): void {
    this.observer?.disconnect();
    this.observer = null;
  }

  private reveal(element: HTMLElement): void {
    element.classList.add('ftco-animated');
  }
}
