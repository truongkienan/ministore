import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { STORE_CONTACT } from '../core/store-contact';
import { ScrollReveal } from '../shared/scroll-reveal';

/**
 * Contact — TASK-211.
 *
 * ---------------------------------------------------------------------------
 * THE FORM IS NOT BUILT, and it is the whole of the template's page.
 * ---------------------------------------------------------------------------
 * `contact.html` is a four-field form — name, email, subject, message — posting
 * to `action="#"`. **No service in this project accepts a message.** A search
 * across all eleven finds nothing, and `notification-service` exists but is
 * unwired behind Q-007.
 *
 * So rendering it would produce a Send Message button that silently does
 * nothing: the shopper types a complaint, presses send, and nothing anywhere
 * receives it. That is strictly worse than having no form — a page with no
 * contact form sends them to the email address, where a form that swallows
 * messages loses them. Same call v11.35 made for the cart's coupon box and
 * v11.58 for the newsletter, and the consequence here is the most direct of the
 * three.
 *
 * WHAT IS BUILT is the contact details, which are real in the sense that
 * matters: they are the ones the top bar has displayed since TASK-121, read
 * from the same constant so the two cannot disagree. See `store-contact.ts` for
 * why the template's visibly-fake placeholders are kept rather than replaced
 * with plausible ones.
 *
 * NO MAP AND NO POSTAL ADDRESS. The template has both; an embedded map needs a
 * third-party script, which Q-010 rules out, and a street address for a store
 * that does not exist is the fabrication `store-contact.ts` exists to avoid.
 */
@Component({
  selector: 'app-contact-page',
  imports: [RouterLink, ScrollReveal],
  template: `
    <div class="hero-wrap hero-bread" style="background-image: url('images/bg_2.jpg');">
      <div class="container">
        <div class="row no-gutters slider-text align-items-center justify-content-center">
          <div class="col-md-9 ftco-animate text-center">
            <p class="breadcrumbs">
              <span class="mr-2"><a routerLink="/">Home</a></span>
              <span>Contact</span>
            </p>
            <h1 class="mb-0 bread">Contact</h1>
          </div>
        </div>
      </div>
    </div>

    <section class="ftco-section contact-section">
      <div class="container">
        <div class="row justify-content-center">
          <div class="col-md-10 heading-section text-center ftco-animate mb-5">
            <h2 class="mb-4">Get in touch</h2>
            <!--
              NO FORM, AND THE PAGE SAYS WHY RATHER THAN LEAVING A GAP. A Send
              Message button with no service behind it loses the message; an
              email address does not.
            -->
            <p>
              There is no contact form on this site yet — nothing would receive the
              message. Email or telephone reaches us directly.
            </p>
          </div>
        </div>

        <div class="row d-flex contact-info mb-5">
          <div class="col-md-6 text-center ftco-animate">
            <div class="border w-100 p-4 rounded">
              <div class="icon d-flex align-items-center justify-content-center">
                <span class="icon-phone2"></span>
              </div>
              <h3 class="mb-2 mt-3">Telephone</h3>
              <p><a [href]="telLink">{{ contact.phone }}</a></p>
            </div>
          </div>

          <div class="col-md-6 text-center ftco-animate">
            <div class="border w-100 p-4 rounded">
              <div class="icon d-flex align-items-center justify-content-center">
                <span class="icon-paper-plane"></span>
              </div>
              <h3 class="mb-2 mt-3">Email</h3>
              <p><a [href]="mailtoLink">{{ contact.email }}</a></p>
            </div>
          </div>
        </div>

        <div class="row justify-content-center">
          <div class="col-md-10 text-center ftco-animate">
            <p class="text-muted mb-0">{{ contact.deliveryNote }}</p>
          </div>
        </div>
      </div>
    </section>
  `,
})
export class ContactPage {
  protected readonly contact = STORE_CONTACT;

  /**
   * `tel:` wants no spaces. The displayed value keeps them for readability, so
   * the link is derived rather than written twice — one fact, one source.
   */
  protected readonly telLink = `tel:${STORE_CONTACT.phone.replace(/\s/g, '')}`;

  protected readonly mailtoLink = `mailto:${STORE_CONTACT.email}`;
}
