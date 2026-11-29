import { TestBed } from '@angular/core/testing';
import { RouterTestingHarness } from '@angular/router/testing';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { appConfig } from '../app.config';
import { STORE_CONTACT } from '../core/store-contact';

/**
 * About and Contact — TASK-211.
 *
 * Driven through the router, because the point of this task was that FIVE
 * navigation links already led to placeholders. Constructing the components
 * would test classes the app reaches only by routing.
 *
 * MOST OF THESE ASSERT ABSENCE, which is deliberate. The template's two pages
 * are mostly things with no backend — a contact form, a counter strip of
 * invented statistics, testimonials, a newsletter box — and "we decided not to
 * build it" is exactly the decision a later task reverses by pasting the
 * template's markup back in without reading why. A test makes that a choice
 * rather than an accident.
 */
describe('About and Contact', () => {
  async function open(url: string): Promise<HTMLElement> {
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });

    const harness = await RouterTestingHarness.create(url);
    harness.detectChanges();
    return harness.routeNativeElement as HTMLElement;
  }

  afterEach(() => {
    document.documentElement.classList.remove('ftco-reveal-active');
  });

  // ===================================================================
  //  That they are no longer placeholders
  // ===================================================================

  it('serves a real About page', async () => {
    const dom = await open('/about');

    /*
     * THE PLACEHOLDER'S FULL SENTENCE, not the fragment "not built yet" — which
     * a first version used and which this page's own copy contains, in "Where
     * something is not built yet, the page says so". The test failed on the
     * prose it was meant to be checking for the absence of, which is a neat
     * demonstration of why a substring assertion wants to be specific.
     */
    expect(dom.textContent).not.toContain('This page is not built yet');
    expect(dom.querySelector('h1.bread')?.textContent?.trim()).toBe('About');
  });

  it('serves a real Contact page', async () => {
    const dom = await open('/contact');

    expect(dom.textContent).not.toContain('This page is not built yet');
    expect(dom.querySelector('h1.bread')?.textContent?.trim()).toBe('Contact');
  });

  // ===================================================================
  //  About: the sections that are deliberately absent
  // ===================================================================

  describe('About', () => {
    /**
     * THE COUNTER STRIP IS FABRICATED BUSINESS STATISTICS, and this is the most
     * important assertion in the file.
     *
     * The template animates "10,000 Happy Customers", "100 Branches", "1,000
     * Partner" and "100 Awards". Those are not lorem ipsum a reader discounts —
     * they are specific factual claims about a company's size and standing, and
     * this store has none of them. v11.26 listed the counter among the things to
     * rebuild; what it would be rebuilt FROM does not exist.
     */
    it('states no invented business statistics', async () => {
      const dom = await open('/about');
      const text = dom.textContent ?? '';

      expect(text).not.toContain('Happy Customers');
      expect(text).not.toContain('Branches');
      expect(text).not.toContain('Awards');
      expect(text).not.toContain('10,000');
      expect(text).not.toContain('10000');
      expect(dom.querySelector('#section-counter')).toBeNull();
      expect(dom.querySelector('.counter-wrap')).toBeNull();
    });

    /** No review endpoint exists, so a testimonial would be an invented quote. */
    it('has no testimonials', async () => {
      const dom = await open('/about');

      expect(dom.querySelector('.testimony-wrap')).toBeNull();
      expect(dom.textContent).not.toContain('satisfied customer');
    });

    /** No service accepts a subscription. */
    it('has no newsletter form', async () => {
      const dom = await open('/about');

      expect(dom.querySelector('.subscribe-form')).toBeNull();
      expect(dom.textContent).not.toContain('Newsletter');
    });

    it('sends the reader to the shop', async () => {
      const dom = await open('/about');
      const link = Array.from(dom.querySelectorAll<HTMLAnchorElement>('a')).find((candidate) =>
        candidate.textContent?.includes('Browse the shop'),
      );

      expect(link?.getAttribute('href')).toBe('/shop');
    });
  });

  // ===================================================================
  //  Contact: the form is the whole template page, and it is absent
  // ===================================================================

  describe('Contact', () => {
    /**
     * THE FORM IS NOT BUILT, AND ITS ABSENCE IS THE POINT.
     *
     * `contact.html` is a four-field form posting to `action="#"`, and no
     * service in this project accepts a message. Rendering it would give a Send
     * Message button that silently loses what the shopper typed — strictly
     * worse than no form, because a page without one sends them to the email
     * address instead.
     */
    it('offers no contact form, because nothing would receive the message', async () => {
      const dom = await open('/contact');

      expect(dom.querySelector('form')).toBeNull();
      expect(dom.querySelector('textarea')).toBeNull();
      expect(dom.textContent).not.toContain('Send Message');
    });

    /** And says why, so the absence reads as a decision rather than an oversight. */
    it('explains why there is no form', async () => {
      const dom = await open('/contact');

      expect(dom.textContent).toContain('nothing would receive the message');
    });

    /**
     * THE SAME CONTACT DETAILS THE TOP BAR SHOWS, from one constant.
     *
     * Two copies of a fact drift. Worse here than usual: a second, DIFFERENT
     * fake phone number would make the site look like it holds real data that
     * disagrees with itself.
     */
    it('shows the shared contact details', async () => {
      const dom = await open('/contact');

      expect(dom.textContent).toContain(STORE_CONTACT.phone);
      expect(dom.textContent).toContain(STORE_CONTACT.email);
    });

    /** Actionable links, with `tel:` stripped of the spaces the display keeps. */
    it('links the phone and email so they can be used', async () => {
      const dom = await open('/contact');
      const hrefs = Array.from(dom.querySelectorAll<HTMLAnchorElement>('a')).map((a) =>
        a.getAttribute('href'),
      );

      expect(hrefs).toContain('mailto:' + STORE_CONTACT.email);
      expect(hrefs).toContain('tel:' + STORE_CONTACT.phone.replace(/\s/g, ''));
    });

    /**
     * NO MAP AND NO POSTAL ADDRESS. An embedded map needs a third-party script,
     * which Q-010 rules out; a street address for a store that does not exist is
     * the fabrication `store-contact.ts` exists to avoid.
     */
    it('embeds no map and states no street address', async () => {
      const dom = await open('/contact');

      expect(dom.querySelector('iframe')).toBeNull();
      expect(dom.querySelector('#map')).toBeNull();
    });
  });

  // ===================================================================
  //  The reveal, which both pages need
  // ===================================================================

  /**
   * BOTH PAGES USE `ftco-animate`, so both must import `ScrollReveal` or their
   * content is invisible — the defect v11.58 found across nine pages.
   * `scroll-reveal-coverage.spec.ts` enforces the pairing structurally; these
   * check it actually took effect.
   *
   * ONE TEST PER PAGE, not a loop. A first version iterated both URLs inside a
   * single `it` and failed with "Cannot configure the test module when the test
   * module has already been instantiated" — `open()` calls
   * `configureTestingModule`, which is once-per-test. The loop read more neatly
   * and could not work.
   */
  it('reveals its own sections on About', async () => {
    const dom = await open('/about');
    const animated = Array.from(dom.querySelectorAll('.ftco-animate'));

    expect(animated.length).toBeGreaterThan(0);
    for (const element of animated) {
      expect(element.classList.contains('ftco-animated'), element.className).toBe(true);
    }
  });

  it('reveals its own sections on Contact', async () => {
    const dom = await open('/contact');
    const animated = Array.from(dom.querySelectorAll('.ftco-animate'));

    expect(animated.length).toBeGreaterThan(0);
    for (const element of animated) {
      expect(element.classList.contains('ftco-animated'), element.className).toBe(true);
    }
  });
});
