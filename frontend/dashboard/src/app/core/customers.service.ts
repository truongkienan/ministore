import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from './api.config';
import { Page } from './inventory.service';

/** `Gender` — ck_customers_gender closes the set, and NULL is allowed. */
export type Gender = 'MALE' | 'FEMALE' | 'OTHER';

/**
 * `InternalCustomerSummaryResponse` — TASK-205.
 *
 * NOTHING HERE IS A CREDENTIAL, and that is a property of the backend rather
 * than a choice made in this file: the `customers` table holds no password and
 * no lockout state. Those live in customer-auth-service's own database, so
 * there is no hash to leak and no "locked" flag this page could show. Worth
 * knowing before anyone adds an Unlock button — it would need a different
 * service, a different permission and a different task.
 */
export interface CustomerSummary {
  readonly id: string;
  readonly email: string;
  readonly fullName: string;
  readonly phone: string | null;
  readonly dateOfBirth: string | null;
  readonly gender: Gender | null;

  /**
   * When the PROFILE row was created, not when the account registered.
   *
   * The two differ by the 1–2 seconds `CustomerRegistered` takes to arrive
   * (TASK-081). The column header says "Profile created" for that reason — a
   * customer who registered a moment ago may not be in this list at all yet.
   */
  readonly createdAt: string;

  readonly updatedAt: string;
}

export interface CustomerSearch {
  /** A case-insensitive PREFIX. A contains-search needs pg_trgm, which V3 omits. */
  readonly email?: string;

  /** A case-insensitive prefix of the full name. */
  readonly name?: string;

  /** Matched EXACTLY — its index is a plain btree on the raw column. */
  readonly phone?: string;

  readonly page?: number;
  readonly size?: number;
}

const CUSTOMERS = `${API_BASE_URL}/api/v1/internal/customers`;

/**
 * The dashboard's customer lookup — TASK-205.
 *
 * THESE ENDPOINTS WERE WRITTEN BY THIS TASK. v11.18 recorded the customer list
 * page as blocked on "an internal-facing endpoint that does not exist", and
 * that was the substantive half: TASK-080's customer endpoints authorize by
 * OWNERSHIP against the token subject, so an internal token has no path through
 * them by design, and none of them lists anybody.
 *
 * THE SEARCH IS SERVER-SIDE, like the orders page and unlike the stock and user
 * listings. `DataTable`'s own filter searches the rows it was handed, which for
 * a paged customer directory is one page — right for tens of staff accounts and
 * wrong for a shopper base.
 *
 * READ ONLY, because the API is. A staff edit would need its own permission, an
 * audit entry and a decision about what happens when the customer edits the
 * same field; `InternalCustomerService` records that as a separate task rather
 * than a missing verb.
 */
@Injectable({ providedIn: 'root' })
export class CustomersService {
  private readonly http = inject(HttpClient);

  search(criteria: CustomerSearch = {}): Observable<Page<CustomerSummary>> {
    let params = new HttpParams().set('page', criteria.page ?? 0).set('size', criteria.size ?? 20);

    // Only non-empty values are sent. An empty `email=` would filter on the
    // empty string server-side — which happens to be treated as absent there,
    // but relying on that would make this file depend on a lenience it does not
    // declare.
    if (criteria.email) {
      params = params.set('email', criteria.email);
    }
    if (criteria.name) {
      params = params.set('name', criteria.name);
    }
    if (criteria.phone) {
      params = params.set('phone', criteria.phone);
    }

    return this.http.get<Page<CustomerSummary>>(CUSTOMERS, { params });
  }

  /**
   * One customer by id.
   *
   * 404 MEANS "NO PROFILE ROW", WHICH IS NOT THE SAME AS "NO ACCOUNT". The row
   * arrives by Kafka 1–2 seconds after registration, so a brand-new customer is
   * genuinely absent here for a moment. The page says "profile" for that
   * reason.
   */
  detail(customerId: string): Observable<CustomerSummary> {
    return this.http.get<CustomerSummary>(`${CUSTOMERS}/${customerId}`);
  }
}
