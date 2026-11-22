import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { ProductCard } from './product-card';
import { ShopProductCard } from '../core/shop.types';
import { routes } from '../app.routes';

/** The one product actually in the development database, copied verbatim. */
const PROBE: ShopProductCard = {
  id: '01a18856-eee7-74ef-bfcf-893d8e3af013',
  name: 'Live Probe Spinach',
  slug: 'live-probe-spinach',
  unitCode: 'kg',
  price: 125.5,
  currency: 'VND',
  compareAtPrice: null,
  discountPercent: null,
  imageUrl: null,
  averageRating: 0,
  reviewCount: 0,
};

/**
 * One product tile — TASK-124.
 *
 * THE FIXTURE IS THE REAL RESPONSE, not an invented one, and that matters:
 * `imageUrl` null, `discountPercent` null and a VND price are what this tile
 * actually receives today, so the fallback paths are the normal paths rather
 * than edge cases nobody exercises.
 */
describe('ProductCard', () => {
  let fixture: ComponentFixture<ProductCard>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ProductCard],
      providers: [provideRouter(routes)],
    }).compileComponents();
  });

  function render(product: ShopProductCard) {
    fixture = TestBed.createComponent(ProductCard);
    fixture.componentRef.setInput('product', product);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('keeps the template’s own tile classes', () => {
    const dom = render(PROBE);

    expect(dom.querySelector('.product')).toBeTruthy();
    expect(dom.querySelector('.img-prod')).toBeTruthy();
    expect(dom.querySelector('.text .pricing .price')).toBeTruthy();
    expect(dom.querySelector('.bottom-area')).toBeTruthy();
  });

  /**
   * `imageUrl` IS NULL IN PRACTICE, not just in theory. Without a fallback the
   * `<img src>` is the string "null" and every tile shows a broken-image icon
   * — which looks like a server problem rather than missing data.
   */
  it('falls back to the template’s photography when there is no image', () => {
    const dom = render(PROBE);
    const img = dom.querySelector<HTMLImageElement>('.img-prod img')!;

    expect(img.getAttribute('src')).toBe('images/product-1.jpg');
    expect(img.getAttribute('src')).not.toContain('null');
    expect(img.getAttribute('alt')).toBe('Live Probe Spinach');
  });

  it('uses the real image when there is one', () => {
    const dom = render({ ...PROBE, imageUrl: '/media/products/kale.jpg' });

    expect(dom.querySelector('.img-prod img')!.getAttribute('src')).toBe('/media/products/kale.jpg');
  });

  /**
   * TESTED FOR null, NOT FOR TRUTHINESS. The server returns null when there is
   * no discount, so `@if (discountPercent)` would also hide a genuine 0% —
   * which cannot occur today and is one rounding change away.
   */
  describe('the discount badge', () => {
    it('is absent when there is no discount', () => {
      const dom = render(PROBE);

      expect(dom.querySelector('.status')).toBeNull();
    });

    it('shows the server’s own percentage', () => {
      const dom = render({ ...PROBE, compareAtPrice: 200, discountPercent: 37 });

      expect(dom.querySelector('.status')?.textContent?.trim()).toBe('37%');
    });

    /** The distinction truthiness would lose. */
    it('shows a zero percent discount rather than hiding it', () => {
      const dom = render({ ...PROBE, compareAtPrice: 200, discountPercent: 0 });

      expect(dom.querySelector('.status')?.textContent?.trim()).toBe('0%');
    });
  });

  describe('pricing', () => {
    /** VND has no minor unit — see money.ts for why this is not cosmetic. */
    it('formats the price in the product’s own currency', () => {
      const dom = render(PROBE);
      const price = dom.querySelector('.price-sale')!.textContent!;

      expect(price).not.toContain('.50');
      expect(price).toContain('126');
    });

    it('shows no struck-through price without a compareAtPrice', () => {
      const dom = render(PROBE);

      expect(dom.querySelector('.price-dc')).toBeNull();
    });

    it('shows both prices when there is a was-price', () => {
      const dom = render({ ...PROBE, currency: 'USD', price: 80, compareAtPrice: 120 });

      expect(dom.querySelector('.price-dc')!.textContent).toMatch(/120[.,]00/);
      expect(dom.querySelector('.price-sale')!.textContent).toMatch(/80[.,]00/);
    });

    /** products.unit_code is NOT NULL with a foreign key (v11.21). */
    it('names the unit the price is per', () => {
      const dom = render(PROBE);

      expect(dom.textContent).toContain('per kg');
    });
  });

  /**
   * ALL THREE ACTION BUTTONS LINK TO THE PRODUCT PAGE — TASK-124's deliberate
   * choice. The template gives each tile an add-to-cart, a buy-now and a
   * heart, and none is owned by this task: add-to-cart and the cart badge are
   * TASK-126, the wishlist is TASK-127, and TASK-125 builds the real versions
   * on the detail page. Routing them keeps the template's markup, kills no
   * control, and pre-empts no later task.
   */
  describe('the action buttons', () => {
    it('routes all three to the product page', () => {
      const dom = render(PROBE);

      for (const selector of ['.add-to-cart', '.buy-now', '.heart']) {
        const link = dom.querySelector<HTMLAnchorElement>(selector);
        expect(link, `${selector} is missing`).toBeTruthy();
        expect(link!.getAttribute('href')).toBe('/product/live-probe-spinach');
      }
    });

    /** None of them is a dead `href="#"`. */
    it('leaves no inert links behind', () => {
      const dom = render(PROBE);

      expect(dom.querySelector('a[href="#"]')).toBeNull();
    });

    it('labels each one for assistive technology', () => {
      const dom = render(PROBE);

      expect(dom.querySelector('.add-to-cart')?.getAttribute('aria-label')).toContain(
        'Live Probe Spinach',
      );
      expect(dom.querySelector('.heart')?.getAttribute('aria-label')).toContain('Save');
    });
  });

  it('links the image and the title to the product page', () => {
    const dom = render(PROBE);

    expect(dom.querySelector<HTMLAnchorElement>('.img-prod')!.getAttribute('href')).toBe(
      '/product/live-probe-spinach',
    );
    expect(dom.querySelector<HTMLAnchorElement>('h3 a')!.getAttribute('href')).toBe(
      '/product/live-probe-spinach',
    );
  });
});
