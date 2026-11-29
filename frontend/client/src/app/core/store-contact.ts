/**
 * The store's contact details, in ONE place — TASK-211.
 *
 * ---------------------------------------------------------------------------
 * THESE ARE THE TEMPLATE'S OBVIOUS PLACEHOLDERS, AND THAT IS DELIBERATE.
 * ---------------------------------------------------------------------------
 * `+ 1235 2355 98` and `youremail@email.com` are what the vegefoods template
 * ships, and what `top-bar.ts` has displayed since TASK-121. They are kept
 * rather than replaced because the alternative is worse in both directions:
 * inventing a plausible phone number and address would put fabricated contact
 * details on a real-looking storefront, and inventing DIFFERENT ones for the
 * contact page would make the site appear to hold real data that disagrees with
 * itself.
 *
 * A visibly fake number is honest about being unset. A plausible one is not.
 *
 * ---------------------------------------------------------------------------
 * WHY A SHARED CONSTANT RATHER THAN THE LITERALS IN TWO TEMPLATES.
 * ---------------------------------------------------------------------------
 * The top bar and the contact page state the same facts, and two copies of a
 * fact drift — this project has recorded that shape repeatedly, most recently
 * where `route.data` and `nav.config.ts` had to be kept in step by a test. When
 * these are replaced with the store's real details, there is one place to edit
 * and nowhere to miss.
 *
 * `store-contact.spec.ts` asserts the top bar renders these values, so a future
 * edit here cannot silently leave the header showing the old ones.
 *
 * NO POSTAL ADDRESS, and its absence is the same decision as the rest of this
 * file. The template's contact page carries one; writing a real-looking street
 * address for a store that does not exist is the thing this file avoids, and an
 * unset address is better said than invented.
 */
export const STORE_CONTACT = {
  /** The template's placeholder. Visibly unset, which is the point. */
  phone: '+ 1235 2355 98',

  email: 'youremail@email.com',

  /**
   * The delivery promise the top bar already makes. Here because the contact
   * page states it too, and it is the kind of claim that must not drift —
   * `shipping-service` is deferred (v11.35), so this is marketing copy and not
   * a rule anything enforces.
   */
  deliveryNote: '3-5 Business days delivery & Free Returns',
} as const;
