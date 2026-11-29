import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { ScrollReveal } from '../shared/scroll-reveal';

/**
 * About — TASK-211.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS EXISTS NOW, HAVING BEEN A RECORDED GAP SINCE v11.26.
 * ---------------------------------------------------------------------------
 * Nothing in Phase 12 owned `about.html` or `contact.html`, and v11.26 recorded
 * that absence rather than inventing a task for it. What makes it a defect
 * rather than missing scope is that **five navigation links already point
 * here**: `site-nav.html` has About and Contact in the main menu, and
 * `site-footer.html` has both in the Menu column plus Contact again under Help.
 * TASK-121 converted those to real `routerLink`s. So the shipped app has
 * navigation leading to a page that says "not built yet" — finishing them
 * completes TASK-121's own links rather than adding product scope.
 *
 * ---------------------------------------------------------------------------
 * THREE OF THE TEMPLATE'S FOUR SECTIONS ARE NOT BUILT, for the same reasons the
 * home page dropped its four (v11.58) — and one of them is worse than the rest.
 *
 *   1. **THE COUNTER STRIP IS FABRICATED BUSINESS STATISTICS.** The template
 *      animates "10,000 Happy Customers", "100 Branches", "1,000 Partner" and
 *      "100 Awards". Those are not lorem ipsum that a reader discounts; they are
 *      specific factual claims about a company's size and standing, and this
 *      store has none of them. v11.26 listed the counter among the things to
 *      rebuild; what it should be rebuilt FROM does not exist, and inventing it
 *      is the one thing a page like this must not do.
 *   2. **THE TESTIMONIAL CAROUSEL** — the shop API has three endpoints and no
 *      review listing, so the five quotes are invented people saying invented
 *      things. Dropped on the home page for the same reason.
 *   3. **THE NEWSLETTER FORM** — no service accepts a subscription.
 *
 * What remains is the welcome section, with copy that says what this actually
 * is. Writing marketing prose about a fictional grocer's heritage would have
 * been the same error as the counters in a softer register.
 *
 * `ScrollReveal` is imported because the markup carries `ftco-animate`, and
 * without it those elements stay at `opacity: 0` — the defect v11.58 found
 * across nine pages. `scroll-reveal-coverage.spec.ts` enforces the pairing.
 */
@Component({
  selector: 'app-about-page',
  imports: [RouterLink, ScrollReveal],
  template: `
    <div class="hero-wrap hero-bread" style="background-image: url('images/bg_1.jpg');">
      <div class="container">
        <div class="row no-gutters slider-text align-items-center justify-content-center">
          <div class="col-md-9 ftco-animate text-center">
            <p class="breadcrumbs">
              <span class="mr-2"><a routerLink="/">Home</a></span>
              <span>About</span>
            </p>
            <h1 class="mb-0 bread">About</h1>
          </div>
        </div>
      </div>
    </div>

    <section class="ftco-section">
      <div class="container">
        <div class="row justify-content-center">
          <div class="col-md-10 heading-section text-center ftco-animate">
            <h2 class="mb-4">A storefront built on real services</h2>

            <!--
              COPY THAT DOES NOT CLAIM ANYTHING THE SYSTEM CANNOT SHOW.
              The template's version welcomed the reader to a grocer with ten
              thousand happy customers and a hundred branches. Those were the
              counter strip's numbers in prose, and they are gone for the same
              reason — see the class comment.
            -->
            <p>
              Vegefoods is the storefront half of MiniStore: a catalogue, a basket, a
              wishlist and an order history, served by eleven independent services behind
              one gateway.
            </p>
            <p>
              Every product, price and stock figure on this site comes from those services
              rather than from this page. Where something is not built yet, the page says so
              instead of filling the space.
            </p>
            <p class="mt-4">
              <a routerLink="/shop" class="btn btn-primary">Browse the shop</a>
            </p>
          </div>
        </div>
      </div>
    </section>
  `,
})
export class AboutPage {}
