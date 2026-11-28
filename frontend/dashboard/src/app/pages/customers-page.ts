import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule } from '@angular/forms';
import { Breadcrumb } from '../layout/breadcrumb';
import { CustomerSummary, CustomersService } from '../core/customers.service';
import { ColumnDef, DataTable } from '../shared/data-table';

/**
 * The dashboard's customer directory — TASK-205.
 *
 * THIS PAGE HAD NO OWNING TASK UNTIL v11.18, and then it was blocked. TASK-134
 * mapped the template's `tables.html` to four routes including `/customers`, and
 * nothing in Phase 13 built it: 140 is internal users, 141 roles, 142 catalog,
 * 143 inventory, 144 orders, 145 audit, 146 build config. v11.17 found the gap;
 * v11.18 recorded it as TASK-205, blocked on an internal-facing endpoint that
 * did not exist.
 *
 * THAT ENDPOINT WAS THE TASK, and this page is the smaller half. TASK-080's
 * customer endpoints authorize by OWNERSHIP, comparing the token subject against
 * the row, so an internal token has no path through them BY DESIGN — and none of
 * them lists anybody. The staff listing had to be written, which meant deciding
 * where it lives; `customer-service`'s own `SecurityConfig` records that
 * decision and the three alternatives rejected.
 *
 * READ ONLY, AND THE PAGE SHOWS NO ACTIONS AT ALL. `customer:read` is the only
 * permission internal-identity seeds for this resource and the API offers no
 * writes, so there is nothing to put behind `*appHasPermission` — which is why
 * this page imports neither that directive nor a form for editing. A row of
 * disabled buttons would imply a capability that does not exist.
 *
 * NO LOCK, UNLOCK, OR RESET PASSWORD, and the reason is structural rather than
 * a scope decision: `customers` holds no credentials. Those live in
 * customer-auth-service's own database, a different service this page does not
 * talk to. A support agent wanting to unlock an account needs an endpoint
 * nobody has written, in a service nobody has routed for the dashboard.
 *
 * THE SEARCH IS SERVER-SIDE, like the orders page. `DataTable`'s filter searches
 * one page of results, which is right for tens of staff accounts and wrong for
 * a shopper base — so it is disabled and these three parameters do the work.
 *
 * EMAIL AND NAME ARE PREFIX SEARCHES; PHONE IS EXACT. The form says so, because
 * a support agent typing the middle of an address and getting nothing would
 * otherwise conclude the customer does not exist. A contains-search needs
 * pg_trgm, which V3 deliberately does not add — an unused extension is a
 * dependency with no consumer.
 */
@Component({
  selector: 'app-customers-page',
  imports: [Breadcrumb, DataTable, ReactiveFormsModule],
  templateUrl: './customers-page.html',
})
export class CustomersPage implements OnInit {
  private readonly customers = inject(CustomersService);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly rows = signal<readonly CustomerSummary[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  protected readonly pageIndex = signal(0);
  protected readonly totalPages = signal(1);
  protected readonly totalCustomers = signal(0);

  protected readonly searchForm = this.formBuilder.nonNullable.group({
    email: [''],
    name: [''],
    phone: [''],
  });

  protected readonly columns = computed<readonly ColumnDef<CustomerSummary>[]>(() => [
    { header: 'Name', value: (row) => row.fullName },
    { header: 'Email', value: (row) => row.email },
    { header: 'Phone', value: (row) => row.phone ?? '—' },

    /*
     * DATE OF BIRTH AND GENDER ARE OPTIONAL PROFILE FIELDS and most rows will
     * have neither. They are shown because the response carries them and a
     * column that silently drops data is worse than one full of em dashes —
     * but they are placed last, after the fields a support agent actually
     * needs.
     */
    { header: 'Date of birth', value: (row) => row.dateOfBirth ?? '—' },
    { header: 'Gender', value: (row) => row.gender ?? '—' },

    /*
     * "Profile created", NOT "Registered". The row is written by the
     * CustomerRegistered consumer 1–2 seconds after the account is created
     * (TASK-081), so this is the profile's age — within seconds of the
     * account's and not the same fact. The authoritative registration time
     * lives in customer-auth-service, which this page cannot reach.
     */
    { header: 'Profile created', value: (row) => row.createdAt.slice(0, 16).replace('T', ' ') },
  ]);

  ngOnInit(): void {
    this.search();
  }

  protected search(page = 0): void {
    this.loading.set(true);
    this.error.set(null);
    this.pageIndex.set(page);

    const criteria = this.searchForm.getRawValue();

    this.customers.search({ ...criteria, page }).subscribe({
      next: (result) => {
        this.rows.set(result.content);
        this.totalPages.set(result.totalPages);
        this.totalCustomers.set(result.totalElements);
        this.loading.set(false);
      },
      error: (failure: unknown) => {
        this.error.set(messageFrom(failure));
        this.loading.set(false);
      },
    });
  }

  protected clearSearch(): void {
    this.searchForm.reset({ email: '', name: '', phone: '' });
    this.search();
  }
}

/**
 * A readable message for a failed search.
 *
 * `fieldErrors` IS ABSENT, NOT EMPTY — `ErrorResponse` is
 * `@JsonInclude(NON_NULL)`, so reading `body.fieldErrors.length` throws on
 * every ordinary error (v11.31). Nothing here reads it; the codes are the
 * signal.
 *
 * 403 IS THE ONE WORTH NAMING. The route guard has already checked
 * `customer:read`, so a 403 here means the token's claims and the dashboard's
 * stored permissions disagree — which happens between a permission being
 * revoked and the next token refresh (v11.20). "Sign in again" is the actual
 * remedy and guessing at anything else would be noise.
 */
function messageFrom(error: unknown): string {
  const status = (error as { status?: unknown } | null)?.status;

  if (status === 403) {
    return 'You no longer have permission to view customers. Signing in again will refresh it.';
  }
  if (status === 0) {
    return 'The dashboard could not reach the server.';
  }

  const code = (error as { error?: { code?: unknown } } | null)?.error?.code;
  return typeof code === 'string'
    ? `The customer search failed (${code}).`
    : 'The customer search failed.';
}
