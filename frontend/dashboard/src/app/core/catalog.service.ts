import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from './api.config';

/** A unit of measure — TASK-142's new endpoint. */
export interface Unit {
  readonly code: string;
  readonly name: string;
}

/** CategoryTreeNode, as `GET /admin/categories` returns it. Recursive. */
export interface CategoryNode {
  readonly id: string;
  readonly name: string;
  readonly slug: string;
  readonly description: string | null;
  readonly displayOrder: number;
  readonly active: boolean;
  readonly children: readonly CategoryNode[];
}

/** CategoryResponse — the flat shape create and update return. */
export interface Category {
  readonly id: string;
  readonly parentId: string | null;
  readonly name: string;
  readonly slug: string;
  readonly description: string | null;
  readonly displayOrder: number;
  readonly active: boolean;
}

export interface CategoryInput {
  readonly name: string;
  readonly slug: string;
  readonly description: string;
  readonly parentId: string | null;
  readonly displayOrder: number;
  readonly active: boolean;
}

/** ProductSummaryResponse — what the unpaged list returns. */
export interface ProductSummary {
  readonly id: string;
  readonly name: string;
  readonly slug: string;
  readonly unitCode: string;

  /** DRAFT, ACTIVE or ARCHIVED — ck_products_status closes the set. */
  readonly status: string;
}

export interface Variant {
  readonly id: string;
  readonly sku: string;
  readonly name: string | null;
  readonly price: string;
  readonly currency: string;
  readonly compareAtPrice: string | null;
  readonly attributes: Record<string, unknown> | null;
  readonly isDefault: boolean;
}

export interface ProductImage {
  readonly id: string;
  readonly variantId: string | null;

  /**
   * RELATIVE to the media root — `/media/products/{uuid}.jpg`, never absolute.
   * v5.4 records why: the host can change without a data migration. Rendering
   * it means prefixing the gateway, which `mediaUrl` below does.
   */
  readonly url: string;

  readonly altText: string | null;
  readonly displayOrder: number;
  readonly isPrimary: boolean;
}

export interface Product {
  readonly id: string;
  readonly name: string;
  readonly slug: string;
  readonly description: string | null;
  readonly unitCode: string;
  readonly status: string;
  readonly averageRating: string;
  readonly reviewCount: number;
  readonly variants: readonly Variant[];
  readonly images: readonly ProductImage[];
}

export interface VariantInput {
  readonly sku: string;
  readonly name: string;
  readonly price: string;

  /**
   * Sent on CREATE only. All variants of a product must share a currency, so
   * `ProductService` reads it when a variant is created and ignores it on
   * update — changing one would silently disagree with its siblings.
   */
  readonly currency?: string;

  readonly compareAtPrice?: string | null;
  readonly isDefault?: boolean;
}

export interface CreateProductInput {
  readonly name: string;
  readonly slug: string;
  readonly description: string;
  readonly unitCode: string;
  readonly variants: readonly VariantInput[];
}

const CATEGORIES = `${API_BASE_URL}/api/v1/admin/categories`;
const PRODUCTS = `${API_BASE_URL}/api/v1/admin/products`;
const UNITS = `${API_BASE_URL}/api/v1/admin/units`;

/**
 * Catalog management — TASK-142.
 *
 * Seventeen endpoints TASK-063 and TASK-064 built, plus the units listing this
 * task added because `products.unit_code` is NOT NULL with a foreign key and
 * nothing exposed the valid set.
 *
 * THREE THINGS ABOUT THIS API SURFACE ARE EASY TO GET WRONG, so they are
 * stated here rather than discovered:
 *
 *   * `DELETE /products/{id}` ARCHIVES. v5.4: ARCHIVED already exists in
 *     ck_products_status, and `order_items.variant_id` and
 *     `inventories.variant_id` hold variant ids with no foreign key, so a hard
 *     delete would leave them dangling.
 *   * `GET /products` INCLUDES ARCHIVED PRODUCTS, deliberately, so an admin can
 *     restore one. A page that does not show the status lists dead products as
 *     if they were live.
 *   * THERE IS NO VARIANT DELETE. Variants get their own sub-resource
 *     endpoints precisely because a nested full replace needs a "remove the
 *     absent" branch, which is the same dangling-reference hazard.
 */
@Injectable({ providedIn: 'root' })
export class CatalogService {
  private readonly http = inject(HttpClient);

  // ---- units --------------------------------------------------------------

  units(): Observable<Unit[]> {
    return this.http.get<Unit[]>(UNITS);
  }

  // ---- categories ---------------------------------------------------------

  /** The whole tree in one request; children nest inside each node. */
  categoryTree(): Observable<CategoryNode[]> {
    return this.http.get<CategoryNode[]>(CATEGORIES);
  }

  createCategory(input: CategoryInput): Observable<Category> {
    return this.http.post<Category>(CATEGORIES, input);
  }

  updateCategory(id: string, input: CategoryInput): Observable<Category> {
    return this.http.put<Category>(`${CATEGORIES}/${id}`, input);
  }

  deleteCategory(id: string): Observable<void> {
    return this.http.delete<void>(`${CATEGORIES}/${id}`);
  }

  // ---- products -----------------------------------------------------------

  /** Unpaged, and includes ARCHIVED rows. See the class comment. */
  products(): Observable<ProductSummary[]> {
    return this.http.get<ProductSummary[]>(PRODUCTS);
  }

  product(id: string): Observable<Product> {
    return this.http.get<Product>(`${PRODUCTS}/${id}`);
  }

  createProduct(input: CreateProductInput): Observable<Product> {
    return this.http.post<Product>(PRODUCTS, input);
  }

  /**
   * Updates the four product-level fields.
   *
   * NOT variants and NOT images — both have their own endpoints, and
   * `UpdateProductRequest` is exactly {name, slug, description, unitCode}.
   */
  updateProduct(
    id: string,
    input: { name: string; slug: string; description: string; unitCode: string },
  ): Observable<Product> {
    return this.http.put<Product>(`${PRODUCTS}/${id}`, input);
  }

  addVariant(productId: string, input: VariantInput): Observable<Product> {
    return this.http.post<Product>(`${PRODUCTS}/${productId}/variants`, input);
  }

  /** Currency is deliberately absent: the server ignores it on update. */
  updateVariant(
    productId: string,
    variantId: string,
    input: Omit<VariantInput, 'currency'>,
  ): Observable<Product> {
    return this.http.put<Product>(`${PRODUCTS}/${productId}/variants/${variantId}`, input);
  }

  publish(id: string): Observable<Product> {
    return this.http.post<Product>(`${PRODUCTS}/${id}/publish`, {});
  }

  unpublish(id: string): Observable<Product> {
    return this.http.post<Product>(`${PRODUCTS}/${id}/unpublish`, {});
  }

  /** Archives rather than deletes — see the class comment. */
  archive(id: string): Observable<void> {
    return this.http.delete<void>(`${PRODUCTS}/${id}`);
  }

  setProductCategories(id: string, categoryIds: readonly string[]): Observable<unknown> {
    return this.http.put(`${PRODUCTS}/${id}/categories`, { categoryIds });
  }

  // ---- images -------------------------------------------------------------

  /**
   * Uploads an image as multipart/form-data.
   *
   * NO Content-Type IS SET, AND THAT IS DELIBERATE. The browser must generate
   * it, because a multipart body is only parseable with the boundary token the
   * browser appends — setting `multipart/form-data` by hand produces a header
   * with no boundary and a 400 that looks like a rejected file.
   *
   * THE SERVER SNIFFS MAGIC BYTES rather than trusting what we send anyway
   * (v5.4): these files are served back from our own origin, so an HTML file
   * accepted as `image/png` would be stored XSS. An HTML payload named .png
   * returns 400 UNSUPPORTED_IMAGE_TYPE no matter what the form claims.
   */
  uploadImage(
    productId: string,
    file: File,
    options: { variantId?: string | null; altText?: string } = {},
  ): Observable<Product> {
    const form = new FormData();
    form.append('file', file);

    if (options.variantId) {
      form.append('variantId', options.variantId);
    }
    if (options.altText) {
      form.append('altText', options.altText);
    }

    return this.http.post<Product>(`${PRODUCTS}/${productId}/images`, form);
  }

  makeImagePrimary(productId: string, imageId: string): Observable<Product> {
    return this.http.put<Product>(`${PRODUCTS}/${productId}/images/${imageId}/primary`, {});
  }

  deleteImage(productId: string, imageId: string): Observable<void> {
    return this.http.delete<void>(`${PRODUCTS}/${productId}/images/${imageId}`);
  }
}

/**
 * Turns a stored relative image path into something an `<img>` can load.
 *
 * `/media/**` is PUBLIC at the gateway — it falls through to the open chain,
 * and catalog-service permits it too. That is correct and necessary: an `<img>`
 * tag cannot send an Authorization header, and storefront product images have
 * to be reachable by anonymous shoppers.
 */
export function mediaUrl(path: string): string {
  return path.startsWith('http') ? path : `${API_BASE_URL}${path}`;
}
