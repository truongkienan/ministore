import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_BASE_URL } from '../core/api.config';
import { CustomerSummary } from '../core/customers.service';
import { Page } from '../core/inventory.service';
import { PermissionService } from '../core/permission.service';
import { CustomersPage } from './customers-page';

const CUSTOMERS = `${API_BASE_URL}/api/v1/internal/customers`;

function customer(overrides: Partial<CustomerSummary> = {}): CustomerSummary {
  return {
    id: '11111111-1111-1111-1111-111111111111',
    email: 'alice@example.invalid',
    fullName: 'Alice Probe',
    phone: '0900000001',
    dateOfBirth: null,
    gender: null,
    createdAt: '2026-11-28T09:15:00Z',
    updatedAt: '2026-11-28T09:15:00Z',
    ...overrides,
  };
}

function page(content: CustomerSummary[], overrides: Partial<Page<CustomerSummary>> = {}): Page<CustomerSummary> {
  return {
    content,
    page: 0,
    size: 20,
    totalElements: content.length,
    totalPages: 1,
    first: true,
    last: true,
    ...overrides,
  };
}

/**
 * The customer directory — TASK-205.
 *
 * THE TESTS THAT MATTER, each a way this page could mislead a support agent
 * rather than merely look wrong:
 *
 *   - An absent phone, date of birth or gender renders an em dash, not the
 *     string "null". Most rows have all three empty.
 *   - A blank search field is NOT sent. Sending `email=` would filter on the
 *     empty string, and the server happening to treat that as absent is a
 *     lenience this client must not depend on.
 *   - The search is SERVER-SIDE, so `DataTable`'s own filter must stay off —
 *     it would search one page of however many thousands and find nothing.
 *   - "Profile created", not "Registered": the row arrives 1–2 seconds after
 *     the account exists, and the page says so in prose as well.
 *   - A 403 names the actual remedy. The route guard already checked
 *     `customer:read`, so a 403 means the token and the stored permissions
 *     disagree — which happens between a revocation and the next refresh.
 */
describe('CustomersPage', () => {
  let fixture: ComponentFixture<CustomersPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;

  interface Options {
    readonly rows?: CustomerSummary[];
    readonly page?: Partial<Page<CustomerSummary>>;
    readonly status?: number;
  }

  async function render(options: Options = {}) {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });

    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(['customer:read']);

    fixture = TestBed.createComponent(CustomersPage);
    fixture.detectChanges();

    const request = http.expectOne((candidate) => candidate.url === CUSTOMERS);
    if (options.status !== undefined) {
      /*
       * `.error(new ProgressEvent(...))` RATHER THAN `.flush('', { status: 0 })`,
       * which is the idiom `auth.service.spec.ts` already uses.
       *
       * A first version used flush() for every status and the status-0 test
       * failed: `flush` builds an HttpErrorResponse from a RESPONSE, and a
       * status of 0 means there was no response at all. Only `error()` produces
       * the shape the browser actually delivers for a transport failure, which
       * is the one `messageFrom` reads.
       */
      request.error(new ProgressEvent('error'), {
        status: options.status,
        statusText: 'Error',
      });
    } else {
      request.flush(page(options.rows ?? [customer()], options.page));
    }

    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
    return request;
  }

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  function setInput(selector: string, value: string): void {
    const input = dom.querySelector<HTMLInputElement>(selector)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  function submit(): void {
    dom.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    fixture.detectChanges();
  }

  // ===================================================================
  //  The listing
  // ===================================================================

  it('lists customers with their contact details', async () => {
    await render({ rows: [customer({ fullName: 'Alice Probe', email: 'alice@example.invalid' })] });

    expect(dom.textContent).toContain('Alice Probe');
    expect(dom.textContent).toContain('alice@example.invalid');
    expect(dom.textContent).toContain('0900000001');
  });

  it('reports how many were found', async () => {
    await render({ rows: [customer()], page: { totalElements: 437 } });

    expect(dom.textContent).toContain('437 found');
  });

  /**
   * MOST ROWS HAVE NO PHONE, NO DATE OF BIRTH AND NO GENDER — all three are
   * optional profile fields. An em dash rather than the string "null", which is
   * what a bare interpolation of a null renders as.
   */
  it('renders an em dash for the fields a customer has not filled in', async () => {
    await render({ rows: [customer({ phone: null, dateOfBirth: null, gender: null })] });

    expect(dom.textContent).not.toContain('null');
    expect(dom.textContent).toContain('—');
  });

  it('shows a date of birth and gender when the customer has given them', async () => {
    await render({ rows: [customer({ dateOfBirth: '1990-04-17', gender: 'FEMALE' })] });

    expect(dom.textContent).toContain('1990-04-17');
    expect(dom.textContent).toContain('FEMALE');
  });

  /**
   * "PROFILE CREATED", NOT "REGISTERED". The row is written by the
   * CustomerRegistered consumer 1–2 seconds after the account exists, so the
   * two are different facts — and the authoritative registration time lives in
   * a service this page cannot reach.
   */
  it('labels the timestamp as the profile, not the registration', async () => {
    await render();

    expect(dom.textContent).toContain('Profile created');
    expect(dom.textContent).not.toContain('Registered');
  });

  /**
   * AND SAYS SO IN PROSE, because the consequence lands on a support agent
   * mid-call: a customer who signed up moments ago is genuinely absent, and
   * "I cannot find you" otherwise reads as "you have no account".
   */
  it('explains that a brand-new customer may not be listed yet', async () => {
    await render();

    expect(dom.textContent).toContain('a moment after registering');
  });

  // ===================================================================
  //  The search
  // ===================================================================

  describe('the search', () => {
    /**
     * A BLANK FIELD IS NOT SENT. `email=` would filter on the empty string;
     * the server treats that as absent, and depending on a lenience it does
     * not declare is how a client breaks when the server tightens.
     */
    it('sends only the fields that were filled in', async () => {
      await render();

      setInput('#searchEmail', 'alice');
      submit();

      const request = http.expectOne((candidate) => candidate.url === CUSTOMERS);
      expect(request.request.params.get('email')).toBe('alice');
      expect(request.request.params.has('name')).toBe(false);
      expect(request.request.params.has('phone')).toBe(false);

      request.flush(page([customer()]));
    });

    it('sends all three when all three are filled in', async () => {
      await render();

      setInput('#searchEmail', 'alice');
      setInput('#searchName', 'Alice');
      setInput('#searchPhone', '0900000001');
      submit();

      const request = http.expectOne((candidate) => candidate.url === CUSTOMERS);
      expect(request.request.params.get('email')).toBe('alice');
      expect(request.request.params.get('name')).toBe('Alice');
      expect(request.request.params.get('phone')).toBe('0900000001');

      request.flush(page([customer()]));
    });

    /** Clearing resets the form AND re-runs unfiltered, not just the form. */
    it('clearing the search runs an unfiltered one', async () => {
      await render();

      setInput('#searchEmail', 'alice');
      submit();
      http.expectOne((candidate) => candidate.url === CUSTOMERS).flush(page([]));
      fixture.detectChanges();

      dom.querySelector<HTMLButtonElement>('button.btn-outline-secondary')!.click();
      fixture.detectChanges();

      const request = http.expectOne((candidate) => candidate.url === CUSTOMERS);
      expect(request.request.params.has('email')).toBe(false);
      request.flush(page([customer()]));
      fixture.detectChanges();

      expect(dom.querySelector<HTMLInputElement>('#searchEmail')!.value).toBe('');
    });

    /**
     * THE HINTS ARE LOAD-BEARING. Email and name are PREFIX searches and phone
     * is exact; a support agent typing the middle of an address and getting
     * nothing would otherwise conclude the customer does not exist.
     */
    it('says which fields match a prefix and which must match in full', async () => {
      await render();

      const text = dom.textContent ?? '';
      expect(text).toContain('Matches the start of the address');
      expect(text).toContain('Matches the start of the name');
      expect(text).toContain('Must match in full');
    });

    /**
     * THE TABLE'S OWN FILTER STAYS OFF. It searches the rows it was handed —
     * one page — so it would find nothing in a directory of thousands while
     * looking exactly like the Orders page's working filter.
     */
    it('offers no client-side filter, because the search is server-side', async () => {
      await render();

      expect(dom.querySelector('input[type="search"]')).toBeNull();
    });
  });

  // ===================================================================
  //  Paging
  // ===================================================================

  describe('paging', () => {
    it('hides the pager when there is one page', async () => {
      await render({ page: { totalPages: 1 } });

      expect(dom.textContent).not.toContain('Page 1 of');
    });

    it('asks the server for the next page', async () => {
      await render({ page: { totalPages: 3, totalElements: 50 } });

      const next = Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find(
        (candidate) => candidate.textContent?.trim() === 'Next',
      )!;
      next.click();
      fixture.detectChanges();

      const request = http.expectOne((candidate) => candidate.url === CUSTOMERS);
      expect(request.request.params.get('page')).toBe('1');

      request.flush(page([customer()], { page: 1, totalPages: 3 }));
      fixture.detectChanges();

      expect(dom.textContent).toContain('Page 2 of 3');
    });

    it('disables Previous on the first page', async () => {
      await render({ page: { totalPages: 3 } });

      const previous = Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find(
        (candidate) => candidate.textContent?.trim() === 'Previous',
      )!;

      expect(previous.disabled).toBe(true);
    });
  });

  // ===================================================================
  //  Failures
  // ===================================================================

  describe('failures', () => {
    /**
     * A 403 HERE MEANS THE TOKEN IS STALE, not that the user lacks the
     * permission — the route guard checked `customer:read` before this page
     * loaded. A permission change reaches a member on their next token refresh
     * (v11.20), so signing in again is the actual remedy and the message says
     * so rather than "access denied".
     */
    it('a 403 names signing in again as the remedy', async () => {
      await render({ status: 403 });

      expect(dom.textContent).toContain('Signing in again');
    });

    it('a network failure says the server could not be reached', async () => {
      await render({ status: 0 });

      expect(dom.textContent).toContain('could not reach the server');
    });

    it('stops loading after a failure rather than showing a spinner forever', async () => {
      await render({ status: 500 });

      expect(dom.textContent).not.toContain('Loading customers');
    });
  });

  // ===================================================================
  //  What this page deliberately does NOT offer
  // ===================================================================

  /**
   * NO ACTIONS AT ALL, and asserted as absent rather than simply left out.
   *
   * `customer:read` is the only permission seeded for this resource and the API
   * offers no writes. The obvious buttons a support agent would reach for are
   * not merely unimplemented: `customers` holds no credentials — those live in
   * customer-auth-service's own database — so Lock, Unlock and Reset password
   * would need a different service, a different permission and a different
   * task. A later change that adds one of them should have to delete this test
   * and read why.
   */
  it('offers no edit, lock or password action', async () => {
    await render();

    const labels = Array.from(dom.querySelectorAll('button')).map((node) =>
      node.textContent?.trim().toLowerCase(),
    );

    expect(labels).not.toContain('edit');
    expect(labels).not.toContain('lock');
    expect(labels).not.toContain('unlock');
    expect(labels).not.toContain('reset password');
    expect(labels).not.toContain('delete');
  });

  /** And says why, so the absence reads as a decision rather than an oversight. */
  it('explains that status and passwords are held elsewhere', async () => {
    await render();

    expect(dom.textContent).toContain('held by the authentication service');
  });
});
