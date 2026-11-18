import { Component, OnInit, TemplateRef, computed, inject, signal, viewChild } from '@angular/core';
import { FormArray, FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Breadcrumb } from '../layout/breadcrumb';
import {
  CatalogService,
  Product,
  ProductSummary,
  Unit,
  mediaUrl,
} from '../core/catalog.service';
import { HasPermission } from '../core/has-permission.directive';
import { ColumnDef, DataTable } from '../shared/data-table';
import { slugify } from './categories-page';

type Panel =
  | { readonly kind: 'none' }
  | { readonly kind: 'create' }
  | { readonly kind: 'detail'; readonly id: string };

/**
 * Product management — TASK-142, second half.
 *
 * THE EXPECTED RESULT IS "a product created in the dashboard appears in the
 * client shop", AND THE CLIENT APP DOES NOT EXIST — `frontend/client` is still
 * a `.gitkeep`. What does exist is the storefront API TASK-065 built, so the
 * chain this page completes is dashboard create → publish → `GET
 * /api/v1/shop/products`. That is the whole mechanism; only the Angular
 * rendering is missing, and the records say so rather than implying a page.
 *
 * PUBLISH STATE IS THEREFORE THE POINT OF THIS PAGE. A DRAFT product is
 * invisible to the storefront — v5.5 records that an unpublished product
 * returns 404 rather than 403, because 403 would confirm it exists — so
 * "create" alone does not satisfy the expected result. Publish does.
 *
 * THREE THINGS THE API DOES THAT A NAIVE PAGE WOULD GET WRONG:
 *
 *   * `GET /admin/products` RETURNS ARCHIVED PRODUCTS, deliberately, so an
 *     admin can restore one. Without the status column this page would list
 *     dead products as though they were live.
 *   * `DELETE` ARCHIVES rather than deletes, because `order_items.variant_id`
 *     and `inventories.variant_id` hold variant ids with no foreign key. So
 *     the button says Archive.
 *   * THERE IS NO VARIANT DELETE, for the same reason. A variant can be added
 *     and edited and never removed, and the page does not pretend otherwise.
 *
 * CURRENCY IS WRITE-ONCE. `ProductService` reads it when a variant is created
 * and ignores it on update, because all variants of one product must share it.
 * The edit form shows it disabled rather than sending a value that is dropped.
 */
@Component({
  selector: 'app-products-page',
  imports: [Breadcrumb, DataTable, HasPermission, ReactiveFormsModule],
  templateUrl: './products-page.html',
})
export class ProductsPage implements OnInit {
  private readonly catalog = inject(CatalogService);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly rows = signal<readonly ProductSummary[]>([]);
  protected readonly units = signal<readonly Unit[]>([]);
  protected readonly detail = signal<Product | null>(null);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly panel = signal<Panel>({ kind: 'none' });

  private readonly statusCell = viewChild.required<TemplateRef<{ $implicit: ProductSummary }>>('statusCell');
  private readonly actionsCell = viewChild.required<TemplateRef<{ $implicit: ProductSummary }>>('actionsCell');

  protected readonly mediaUrl = mediaUrl;

  /** Create: product fields plus at least one variant, which @NotEmpty requires. */
  protected readonly createForm = this.formBuilder.nonNullable.group({
    name: ['', [Validators.required, Validators.maxLength(200)]],
    slug: [
      '',
      [Validators.required, Validators.pattern(/^[a-z0-9]+(-[a-z0-9]+)*$/), Validators.maxLength(220)],
    ],
    description: [''],
    unitCode: ['', Validators.required],
    variants: this.formBuilder.array([this.newVariantGroup()]),
  });

  protected readonly editForm = this.formBuilder.nonNullable.group({
    name: ['', [Validators.required, Validators.maxLength(200)]],
    slug: [
      '',
      [Validators.required, Validators.pattern(/^[a-z0-9]+(-[a-z0-9]+)*$/), Validators.maxLength(220)],
    ],
    description: [''],
    unitCode: ['', Validators.required],
  });

  /** Adding a variant to an existing product — currency included, once. */
  protected readonly variantForm = this.formBuilder.nonNullable.group({
    sku: ['', [Validators.required, Validators.maxLength(64)]],
    name: ['', Validators.maxLength(150)],
    price: ['', [Validators.required, Validators.pattern(/^\d+(\.\d{1,4})?$/)]],
    currency: ['VND', [Validators.required, Validators.pattern(/^[A-Z]{3}$/)]],
  });

  protected readonly altText = signal('');

  protected readonly columns = computed<readonly ColumnDef<ProductSummary>[]>(() => [
    { header: 'Name', value: (product) => product.name },
    { header: 'Slug', value: (product) => product.slug },
    { header: 'Unit', value: (product) => product.unitCode },
    {
      header: 'Status',
      value: (product) => product.status,
      template: this.statusCell(),
    },
    {
      header: '',
      value: () => '',
      sortable: false,
      cellClass: 'text-right',
      template: this.actionsCell(),
    },
  ]);

  protected get createVariants(): FormArray {
    return this.createForm.controls.variants;
  }

  ngOnInit(): void {
    this.reload();

    this.catalog.units().subscribe({
      next: (units) => this.units.set(units),
      // The list still works without units; only the create form degrades,
      // and it says so there rather than offering an empty dropdown.
      error: () => this.units.set([]),
    });
  }

  protected reload(): void {
    this.loading.set(true);
    this.error.set(null);

    this.catalog.products().subscribe({
      next: (products) => {
        this.rows.set(products);
        this.loading.set(false);
      },
      error: (error: unknown) => {
        this.error.set(messageFrom(error));
        this.loading.set(false);
      },
    });
  }

  // ---- panels -------------------------------------------------------------

  protected openCreate(): void {
    this.createForm.reset({ name: '', slug: '', description: '', unitCode: '' });
    this.createVariants.clear();
    this.createVariants.push(this.newVariantGroup());
    this.notice.set(null);
    this.panel.set({ kind: 'create' });
  }

  protected openDetail(product: ProductSummary): void {
    this.notice.set(null);
    this.detail.set(null);
    this.panel.set({ kind: 'detail', id: product.id });

    this.catalog.product(product.id).subscribe({
      next: (full) => {
        this.detail.set(full);
        this.editForm.setValue({
          name: full.name,
          slug: full.slug,
          description: full.description ?? '',
          unitCode: full.unitCode,
        });
      },
      error: (error: unknown) => this.error.set(messageFrom(error)),
    });
  }

  protected closePanel(): void {
    this.panel.set({ kind: 'none' });
    this.detail.set(null);
  }

  protected addVariantRow(): void {
    this.createVariants.push(this.newVariantGroup());
  }

  /** Slug derivation, shared with the categories page. */
  protected onNameInput(value: string): void {
    if (this.createForm.controls.slug.dirty) {
      return;
    }
    this.createForm.controls.slug.setValue(slugify(value));
  }

  // ---- actions ------------------------------------------------------------

  protected submitCreate(): void {
    if (this.createForm.invalid || this.busy()) {
      this.createForm.markAllAsTouched();
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.catalog.createProduct(this.createForm.getRawValue()).subscribe({
      next: (created) => {
        this.busy.set(false);
        this.notice.set(
          `Created ${created.name} as a DRAFT. Publish it before it appears in the shop.`,
        );
        this.reload();
        // Straight into the detail panel: a new product has no images and is
        // not published, so stopping at the list leaves the obvious next steps
        // two clicks away.
        this.panel.set({ kind: 'detail', id: created.id });
        this.detail.set(created);
        this.editForm.setValue({
          name: created.name,
          slug: created.slug,
          description: created.description ?? '',
          unitCode: created.unitCode,
        });
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  protected submitEdit(id: string): void {
    if (this.editForm.invalid || this.busy()) {
      this.editForm.markAllAsTouched();
      return;
    }

    this.run(this.catalog.updateProduct(id, this.editForm.getRawValue()), 'Saved.');
  }

  protected submitVariant(id: string): void {
    if (this.variantForm.invalid || this.busy()) {
      this.variantForm.markAllAsTouched();
      return;
    }

    const value = this.variantForm.getRawValue();
    this.run(this.catalog.addVariant(id, value), `Added variant ${value.sku}.`);
    this.variantForm.reset({ sku: '', name: '', price: '', currency: value.currency });
  }

  protected publish(product: ProductSummary | Product): void {
    this.run(this.catalog.publish(product.id), `${product.name} is live in the shop.`);
  }

  protected unpublish(product: ProductSummary | Product): void {
    this.run(
      this.catalog.unpublish(product.id),
      `${product.name} is a DRAFT again and no longer in the shop.`,
    );
  }

  protected archive(product: ProductSummary): void {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.catalog.archive(product.id).subscribe({
      next: () => {
        this.busy.set(false);
        this.notice.set(`Archived ${product.name}. It stays listed here so it can be restored.`);
        this.reload();
        this.closePanel();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  protected onFileChosen(productId: string, input: HTMLInputElement): void {
    const file = input.files?.[0];
    if (file === undefined || this.busy()) {
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.catalog.uploadImage(productId, file, { altText: this.altText() }).subscribe({
      next: (product) => {
        this.busy.set(false);
        this.detail.set(product);
        this.notice.set('Image uploaded.');
        this.altText.set('');
        // Clear the input, or choosing the same file again raises no change
        // event and the upload appears to do nothing.
        input.value = '';
      },
      error: (error: unknown) => {
        this.busy.set(false);
        // The server sniffs magic bytes rather than trusting the content type,
        // so an HTML file named .png comes back 400 UNSUPPORTED_IMAGE_TYPE.
        // Its message is more useful than ours.
        this.error.set(messageFrom(error));
        input.value = '';
      },
    });
  }

  protected makePrimary(productId: string, imageId: string): void {
    this.run(this.catalog.makeImagePrimary(productId, imageId), 'Primary image changed.');
  }

  protected removeImage(productId: string, imageId: string): void {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);

    this.catalog.deleteImage(productId, imageId).subscribe({
      next: () => {
        this.busy.set(false);
        this.notice.set('Image removed.');
        // Re-read rather than splicing locally: deleting the primary image
        // promotes another server-side (the v5.4 defect), and guessing which
        // would put the page out of step with the database.
        this.catalog.product(productId).subscribe({ next: (full) => this.detail.set(full) });
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  protected badgeClass(status: string): string {
    switch (status) {
      case 'ACTIVE':
        return 'badge badge-success';
      case 'DRAFT':
        return 'badge badge-warning';
      default:
        return 'badge badge-secondary';
    }
  }

  /** Shared tail for the actions that return a Product and refresh the view. */
  private run(request: ReturnType<CatalogService['publish']>, message: string): void {
    this.busy.set(true);
    this.error.set(null);

    request.subscribe({
      next: (product) => {
        this.busy.set(false);
        this.notice.set(message);
        this.detail.set(product);
        this.reload();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  private newVariantGroup() {
    return this.formBuilder.nonNullable.group({
      sku: ['', [Validators.required, Validators.maxLength(64)]],
      name: ['', Validators.maxLength(150)],
      price: ['', [Validators.required, Validators.pattern(/^\d+(\.\d{1,4})?$/)]],
      // Four decimal places, matching NUMERIC(19,4) and the @Digits
      // constraint. v9.7 records that a price with greater scale is REJECTED
      // rather than rounded, because ck_order_items_line_total compares stored
      // values and silent rounding would turn a correct calculation into a
      // constraint violation at commit.
      currency: ['VND', [Validators.required, Validators.pattern(/^[A-Z]{3}$/)]],
      isDefault: [false],
    });
  }
}

function messageFrom(error: unknown): string {
  const body = (error as { error?: { message?: unknown } } | null)?.error;

  if (body !== undefined && body !== null && typeof body.message === 'string') {
    return body.message;
  }

  const status = (error as { status?: unknown } | null)?.status;

  if (status === 403) {
    return 'Your account does not hold the permission for that.';
  }

  return status === 0
    ? 'Could not reach the server. Check that the API gateway is running.'
    : 'That did not work. Try again.';
}
