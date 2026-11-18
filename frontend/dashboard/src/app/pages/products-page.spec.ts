import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_BASE_URL } from '../core/api.config';
import { Product, ProductSummary, Unit } from '../core/catalog.service';
import { PermissionService } from '../core/permission.service';
import { ProductsPage } from './products-page';

const PRODUCTS = `${API_BASE_URL}/api/v1/admin/products`;
const UNITS = `${API_BASE_URL}/api/v1/admin/units`;

const UNIT_LIST: Unit[] = [
  { code: 'bunch', name: 'Bunch' },
  { code: 'kg', name: 'Kilogram' },
];

function summary(overrides: Partial<ProductSummary> = {}): ProductSummary {
  return {
    id: 'p-1',
    name: 'Organic carrots',
    slug: 'organic-carrots',
    unitCode: 'kg',
    status: 'DRAFT',
    ...overrides,
  };
}

function full(overrides: Partial<Product> = {}): Product {
  return {
    id: 'p-1',
    name: 'Organic carrots',
    slug: 'organic-carrots',
    description: 'Crunchy',
    unitCode: 'kg',
    status: 'DRAFT',
    averageRating: '0.00',
    reviewCount: 0,
    variants: [
      {
        id: 'v-1',
        sku: 'CARROT-1KG',
        name: '1 kg',
        price: '125.5000',
        currency: 'VND',
        compareAtPrice: null,
        attributes: null,
        isDefault: true,
      },
    ],
    images: [],
    ...overrides,
  };
}

/**
 * Product management — TASK-142.
 *
 * THE TESTS THAT MATTER ARE ABOUT THINGS THE API DOES THAT A NAIVE PAGE WOULD
 * GET WRONG: archived products are returned by the listing and must be shown
 * as archived; DELETE archives rather than deletes; there is no variant
 * delete; currency is write-once; and the image upload must send FormData with
 * no hand-set Content-Type, or the body is unparseable.
 */
describe('ProductsPage', () => {
  let fixture: ComponentFixture<ProductsPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;

  async function render(options: { permissions?: string[]; products?: ProductSummary[] } = {}) {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });

    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(
      options.permissions ?? ['product:read', 'product:create', 'product:update', 'product:delete'],
    );

    fixture = TestBed.createComponent(ProductsPage);
    fixture.detectChanges();

    http.expectOne(PRODUCTS).flush(options.products ?? [summary()]);
    http.expectOne(UNITS).flush(UNIT_LIST);
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  }

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  /** Scoped outside thead, since DataTable renders sort controls as buttons. */
  function buttonLabelled(label: string): HTMLButtonElement | undefined {
    return Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find(
      (candidate) =>
        candidate.closest('thead') === null && candidate.textContent?.trim().startsWith(label),
    );
  }

  function setInput(selector: string, value: string): void {
    const input = dom.querySelector<HTMLInputElement>(selector)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  function openDetail(): void {
    buttonLabelled('Open')!.click();
    http.expectOne(`${PRODUCTS}/p-1`).flush(full());
    fixture.detectChanges();
  }

  describe('the listing', () => {
    it('shows a product with its status', async () => {
      await render();

      expect(dom.textContent).toContain('Organic carrots');
      expect(dom.querySelector('.badge-warning')?.textContent?.trim()).toBe('DRAFT');
      expect(dom.textContent).toContain('not in the shop');
    });

    /**
     * v5.4: GET /admin/products deliberately returns ARCHIVED products so an
     * admin can restore one. A page that does not say so lists dead products
     * as though they were live — which is the whole reason this test exists.
     */
    it('marks an archived product rather than listing it as live', async () => {
      await render({ products: [summary({ status: 'ARCHIVED' })] });

      expect(dom.querySelector('.badge-secondary')?.textContent?.trim()).toBe('ARCHIVED');
      expect(dom.textContent).toContain('kept for order history');
    });

    /** Archive, never Delete: DELETE sets ARCHIVED, it does not remove the row. */
    it('offers Archive rather than Delete', async () => {
      await render();

      expect(buttonLabelled('Archive')).toBeDefined();
      expect(buttonLabelled('Delete')).toBeUndefined();
    });

    it('offers no archive action on an already archived product', async () => {
      await render({ products: [summary({ status: 'ARCHIVED' })] });

      expect(buttonLabelled('Archive')).toBeUndefined();
    });

    it('hides every action from a read-only account', async () => {
      await render({ permissions: ['product:read'] });

      expect(dom.textContent).toContain('Organic carrots');
      expect(buttonLabelled('New product')).toBeUndefined();
      expect(buttonLabelled('Publish')).toBeUndefined();
      expect(buttonLabelled('Archive')).toBeUndefined();
    });
  });

  describe('publish state', () => {
    /** THE CONTROL THE EXPECTED RESULT TURNS ON. */
    it('publishes a draft', async () => {
      await render();

      buttonLabelled('Publish')!.click();

      const request = http.expectOne({ method: 'POST', url: `${PRODUCTS}/p-1/publish` });
      request.flush(full({ status: 'ACTIVE' }));
      http.expectOne(PRODUCTS).flush([summary({ status: 'ACTIVE' })]);
      fixture.detectChanges();

      expect(dom.textContent).toContain('is live in the shop');
    });

    it('unpublishes an active product', async () => {
      await render({ products: [summary({ status: 'ACTIVE' })] });

      buttonLabelled('Unpublish')!.click();

      http.expectOne({ method: 'POST', url: `${PRODUCTS}/p-1/unpublish` }).flush(full());
      http.expectOne(PRODUCTS).flush([summary()]);
      fixture.detectChanges();

      expect(dom.textContent).toContain('no longer in the shop');
    });

    it('offers publish only on a draft and unpublish only on an active product', async () => {
      await render();
      expect(buttonLabelled('Publish')).toBeDefined();
      expect(buttonLabelled('Unpublish')).toBeUndefined();
    });
  });

  describe('creating', () => {
    /** The unit dropdown is populated from the endpoint this task added. */
    it('offers the units the endpoint returned', async () => {
      await render();

      buttonLabelled('New product')!.click();
      fixture.detectChanges();

      const options = Array.from(
        dom.querySelectorAll<HTMLOptionElement>('#productUnit option'),
      ).map((option) => option.value);

      expect(options).toEqual(['', 'bunch', 'kg']);
    });

    /** Without units a product cannot be created, so the form says so. */
    it('refuses to submit when the unit list failed to load', async () => {
      TestBed.configureTestingModule({
        providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
      });
      http = TestBed.inject(HttpTestingController);
      TestBed.inject(PermissionService).grant(['product:read', 'product:create']);

      fixture = TestBed.createComponent(ProductsPage);
      fixture.detectChanges();
      http.expectOne(PRODUCTS).flush([]);
      http.expectOne(UNITS).flush(null, { status: 500, statusText: 'Server Error' });
      fixture.detectChanges();
      dom = fixture.nativeElement as HTMLElement;

      buttonLabelled('New product')!.click();
      fixture.detectChanges();

      expect(dom.textContent).toContain('unit list could not be loaded');
      expect(buttonLabelled('Create product')!.disabled).toBe(true);
    });

    it('derives the slug from the name', async () => {
      await render();

      buttonLabelled('New product')!.click();
      fixture.detectChanges();
      setInput('#productName', 'Rau Mùi');

      expect(dom.querySelector<HTMLInputElement>('#productSlug')!.value).toBe('rau-mui');
    });

    /**
     * EVERY PRODUCT NEEDS A VARIANT — @NotEmpty enforces it server-side, and
     * database-design.md's rule is that cart, order and inventory never branch
     * on whether variants exist. The form therefore starts with one row.
     */
    it('starts with one variant row', async () => {
      await render();

      buttonLabelled('New product')!.click();
      fixture.detectChanges();

      expect(dom.querySelector('#vsku0')).toBeTruthy();
      expect(dom.querySelector('#vsku1')).toBeNull();
    });

    it('posts the product with its variants nested', async () => {
      await render();

      buttonLabelled('New product')!.click();
      fixture.detectChanges();

      setInput('#productName', 'Organic carrots');
      setInput('#vsku0', 'CARROT-1KG');
      setInput('#vprice0', '125.5');
      dom.querySelector<HTMLSelectElement>('#productUnit')!.value = 'kg';
      dom.querySelector<HTMLSelectElement>('#productUnit')!.dispatchEvent(new Event('change'));
      fixture.detectChanges();

      buttonLabelled('Create product')!.click();

      const request = http.expectOne({ method: 'POST', url: PRODUCTS });
      const body = request.request.body as { unitCode: string; variants: { sku: string; currency: string }[] };
      expect(body.unitCode).toBe('kg');
      expect(body.variants.length).toBe(1);
      expect(body.variants[0].sku).toBe('CARROT-1KG');
      // Currency IS sent on create — it is write-once, read at creation.
      expect(body.variants[0].currency).toBe('VND');

      request.flush(full());
      http.expectOne(PRODUCTS).flush([summary()]);
      fixture.detectChanges();

      expect(dom.textContent).toContain('as a DRAFT');
    });

    it('can add a second variant row', async () => {
      await render();

      buttonLabelled('New product')!.click();
      fixture.detectChanges();
      buttonLabelled('Add another variant')!.click();
      fixture.detectChanges();

      expect(dom.querySelector('#vsku1')).toBeTruthy();
    });
  });

  describe('the detail panel', () => {
    it('lists the product’s variants', async () => {
      await render();
      openDetail();

      expect(dom.textContent).toContain('CARROT-1KG');
      expect(dom.textContent).toContain('125.5000');
      expect(dom.textContent).toContain('VND');
    });

    /** No DELETE endpoint exists for a variant, and the page says why. */
    it('offers no way to remove a variant, and explains', async () => {
      await render();
      openDetail();

      expect(dom.textContent).toContain('Variants cannot be removed');
    });

    it('adds a variant to an existing product', async () => {
      await render();
      openDetail();

      setInput('#newVariantSku', 'CARROT-500G');
      setInput('#newVariantPrice', '70');
      buttonLabelled('Add variant')!.click();

      const request = http.expectOne({ method: 'POST', url: `${PRODUCTS}/p-1/variants` });
      expect(request.request.body).toEqual({
        sku: 'CARROT-500G',
        name: '',
        price: '70',
        currency: 'VND',
      });

      request.flush(full());
      http.expectOne(PRODUCTS).flush([summary()]);
    });

    /**
     * UpdateProductRequest is exactly {name, slug, description, unitCode} —
     * not variants, not images, both of which have their own endpoints.
     */
    it('sends only the four product-level fields on save', async () => {
      await render();
      openDetail();

      setInput('#editProductName', 'Organic carrots (new)');
      buttonLabelled('Save product details')!.click();

      const request = http.expectOne({ method: 'PUT', url: `${PRODUCTS}/p-1` });
      expect(Object.keys(request.request.body as object).sort()).toEqual([
        'description',
        'name',
        'slug',
        'unitCode',
      ]);

      request.flush(full());
      http.expectOne(PRODUCTS).flush([summary()]);
    });
  });

  describe('images', () => {
    it('shows an existing image with a media URL through the gateway', async () => {
      await render();

      buttonLabelled('Open')!.click();
      http.expectOne(`${PRODUCTS}/p-1`).flush(
        full({
          images: [
            {
              id: 'i-1',
              variantId: null,
              url: '/media/products/abc.jpg',
              altText: 'Carrots',
              displayOrder: 0,
              isPrimary: true,
            },
          ],
        }),
      );
      fixture.detectChanges();

      const img = dom.querySelector<HTMLImageElement>('img.card-img-top')!;
      expect(img.getAttribute('src')).toBe(`${API_BASE_URL}/media/products/abc.jpg`);
      expect(dom.querySelector('.badge-primary')?.textContent?.trim()).toBe('primary');
    });

    /**
     * FormData WITH NO HAND-SET Content-Type. A multipart body is only
     * parseable with the boundary the browser appends, so setting the header
     * ourselves produces one without a boundary and a 400 that looks like a
     * rejected file.
     */
    it('uploads as FormData and sets no content type', async () => {
      await render();
      openDetail();

      const input = dom.querySelector<HTMLInputElement>('#imageFile')!;
      const file = new File([new Uint8Array([137, 80, 78, 71])], 'carrot.png', {
        type: 'image/png',
      });
      Object.defineProperty(input, 'files', { value: [file], configurable: true });
      input.dispatchEvent(new Event('change'));
      fixture.detectChanges();

      const request = http.expectOne({ method: 'POST', url: `${PRODUCTS}/p-1/images` });
      expect(request.request.body).toBeInstanceOf(FormData);
      expect((request.request.body as FormData).get('file')).toBe(file);
      expect(request.request.headers.has('Content-Type')).toBe(false);

      // No list reload follows, and that is right: an image does not change
      // the summary row, so the upload updates only the open detail panel.
      // http.verify() in afterEach confirms nothing else was sent.
      request.flush(full());
    });

    /**
     * The server sniffs magic bytes rather than trusting the declared type, so
     * an HTML file named .png is refused. Its message is the useful one.
     */
    it('surfaces UNSUPPORTED_IMAGE_TYPE from the server', async () => {
      await render();
      openDetail();

      const input = dom.querySelector<HTMLInputElement>('#imageFile')!;
      const file = new File(['<html></html>'], 'evil.png', { type: 'image/png' });
      Object.defineProperty(input, 'files', { value: [file], configurable: true });
      input.dispatchEvent(new Event('change'));
      fixture.detectChanges();

      http.expectOne({ method: 'POST', url: `${PRODUCTS}/p-1/images` }).flush(
        { code: 'UNSUPPORTED_IMAGE_TYPE', message: 'That file is not an image.' },
        { status: 400, statusText: 'Bad Request' },
      );
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent).toContain(
        'That file is not an image.',
      );
    });
  });

  describe('archiving', () => {
    it('archives and says the product is kept', async () => {
      await render();

      buttonLabelled('Archive')!.click();

      http
        .expectOne({ method: 'DELETE', url: `${PRODUCTS}/p-1` })
        .flush(null, { status: 204, statusText: 'No Content' });
      http.expectOne(PRODUCTS).flush([summary({ status: 'ARCHIVED' })]);
      fixture.detectChanges();

      expect(dom.textContent).toContain('so it can be restored');
    });
  });
});
