import { TestBed } from '@angular/core/testing';
import { ApplicationRef } from '@angular/core';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { RouterTestingHarness } from '@angular/router/testing';
import { appConfig } from '../app.config';
import { ADDRESS, CART, PROFILE } from '../core/api.config';
import { SessionStore } from '../core/session.store';
import { CustomerAddress } from '../core/address.types';
import { CustomerProfile } from '../core/profile.types';

const ID1 = '01a20c24-9b81-7a00-9ee1-885e1089ce65';
const ID2 = '01a20c24-a027-7a58-a9d5-093a5f0350f7';

function profile(overrides: Partial<CustomerProfile> = {}): CustomerProfile {
  return {
    id: '01a20c24-8f41-7e05-b825-a998fd5f1341',
    email: 'probe131@example.com',
    fullName: 'Probe One Three One',
    phone: null,
    dateOfBirth: null,
    gender: null,
    avatarUrl: null,
    createdAt: '2026-11-24T06:00:53.597135Z',
    updatedAt: '2026-11-24T06:00:53.597135Z',
    ...overrides,
  };
}

/** Codes come back as canonical zero-padded STRINGS — probed. */
function address(overrides: Partial<CustomerAddress> = {}): CustomerAddress {
  return {
    id: ID1,
    recipientName: 'Alpha Recipient',
    phone: '0900000001',
    line1: '1 Alpha Street',
    wardCode: '900101',
    wardName: 'DEV Ward Alpha (Ha Noi)',
    provinceCode: '01',
    provinceName: 'Ha Noi',
    countryCode: 'VN',
    countryName: 'Vietnam',
    isDefault: true,
    createdAt: '2026-11-24T06:00:55.427645900Z',
    updatedAt: '2026-11-24T06:00:55.427645900Z',
    ...overrides,
  };
}

function cart() {
  return {
    lines: [],
    unknownVariantIds: [],
    currency: 'VND',
    lineCount: 0,
    totalQuantity: 0,
    total: '0.0000',
    availabilityKnown: true,
  };
}

interface Refusal {
  readonly httpStatus: number;
  readonly code: string;
  readonly message: string;
}

function isRefusal(value: unknown): value is Refusal {
  return typeof value === 'object' && value !== null && 'httpStatus' in value;
}

/**
 * Profile and address book — TASK-131.
 *
 * `/account` IS INSIDE TASK-123's GUARDED GROUP, so every test signs in first.
 *
 * THE MARKER FIELD IS `httpStatus`, NOT `status`. TASK-130's spec learned this
 * the expensive way: `OrderResponse` has a `status` field, so a discriminator
 * named `status` classified every success as a failure and fourteen tests
 * failed with nothing wrong in the page. A discriminator must not collide with
 * the payload it discriminates against.
 */
describe('AccountPage', () => {
  let http: HttpTestingController;
  let app: ApplicationRef;

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [...appConfig.providers, provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    app = TestBed.inject(ApplicationRef);
    TestBed.inject(SessionStore).setAccessToken('a-live-token', 900);
  });

  afterEach(() => localStorage.clear());

  /** Drain, tick, flush — interleaved, the only ordering a navigation allows. */
  async function open(
    me: CustomerProfile | Refusal = profile(),
    addresses: readonly CustomerAddress[] | Refusal = [],
  ) {
    const harness = await RouterTestingHarness.create('/account');

    for (let pass = 0; pass < 4; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
      for (const request of http.match((r) => r.url === CART.get && r.method === 'GET')) {
        request.flush(cart());
      }
      for (const request of http.match((r) => r.url === PROFILE.me && r.method === 'GET')) {
        if (isRefusal(me)) {
          request.flush(
            { status: me.httpStatus, code: me.code, message: me.message },
            { status: me.httpStatus, statusText: 'Error' },
          );
        } else {
          request.flush(me);
        }
      }
      for (const request of http.match(
        (r) => r.url === ADDRESS.myAddresses && r.method === 'GET',
      )) {
        if (isRefusal(addresses)) {
          request.flush(
            { status: addresses.httpStatus, code: addresses.code, message: addresses.message },
            { status: addresses.httpStatus, statusText: 'Error' },
          );
        } else {
          request.flush(addresses);
        }
      }
    }
    harness.detectChanges();

    return { harness, dom: () => harness.routeNativeElement as HTMLElement };
  }

  async function settle(harness: { detectChanges: () => void }) {
    for (let pass = 0; pass < 3; pass += 1) {
      await new Promise((resolve) => setTimeout(resolve, 0));
      app.tick();
    }
    harness.detectChanges();
  }

  function button(dom: HTMLElement, text: string): HTMLButtonElement | undefined {
    return Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find(
      (b) => b.textContent?.trim() === text,
    );
  }

  function set(dom: HTMLElement, selector: string, value: string): void {
    const field = dom.querySelector<HTMLInputElement | HTMLSelectElement>(selector)!;
    field.value = value;
    field.dispatchEvent(new Event(field instanceof HTMLSelectElement ? 'change' : 'input'));
  }

  // =========================================================================
  // the profile
  // =========================================================================

  describe('the profile', () => {
    it('shows what the server returned, and "Not set" for the nulls', async () => {
      const { dom } = await open();

      const text = dom().textContent!;
      expect(text).toContain('probe131@example.com');
      expect(text).toContain('Probe One Three One');
      expect(text).toContain('Not set');
    });

    /**
     * THE RETRYABLE 404. TASK-081 creates the row from a Kafka event; probed at
     * 404 t=1.58s and 200 t=2.05s after registration. Calling it an error — or
     * worse, "you have no account" — would be wrong about the one thing the
     * shopper just did.
     */
    it('reads the Kafka-window 404 as "still setting up", with a retry', async () => {
      const { dom } = await open({
        httpStatus: 404,
        code: 'RESOURCE_NOT_FOUND',
        message: 'Customer profile not found: abc',
      });

      expect(dom().textContent).toContain('still setting up');
      expect(button(dom(), 'Check again')).toBeDefined();
      /* Not an error, and not a denial that the account exists. */
      expect(dom().querySelector('.alert-danger')).toBeNull();
      expect(dom().textContent).not.toContain('no account');
    });

    it('re-reads when the retry is clicked', async () => {
      const { harness, dom } = await open({
        httpStatus: 404,
        code: 'RESOURCE_NOT_FOUND',
        message: 'Customer profile not found: abc',
      });

      button(dom(), 'Check again')!.click();
      await settle(harness);

      const again = http.match((r) => r.url === PROFILE.me && r.method === 'GET');
      expect(again.length).toBe(1);
      again[0].flush(profile());
      await settle(harness);

      expect(dom().textContent).toContain('Probe One Three One');
      expect(dom().textContent).not.toContain('still setting up');
    });

    it('treats any OTHER failure as an error, not as the window', async () => {
      const { dom } = await open({
        httpStatus: 500,
        code: 'INTERNAL',
        message: 'The profile is unavailable.',
      });

      expect(dom().querySelector('.alert-danger')!.textContent).toContain(
        'The profile is unavailable.',
      );
      expect(dom().textContent).not.toContain('still setting up');
    });

    it('offers the email but will not let it be edited', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Edit profile')!.click();
      await settle(harness);

      const email = dom().querySelector<HTMLInputElement>('#email')!;
      expect(email.value).toBe('probe131@example.com');
      /*
       * `UpdateProfileRequest` has NO email field, so an editable box would
       * accept input, submit, report success and change nothing.
       */
      expect(email.disabled).toBe(true);
      expect(dom().textContent).toContain('not changed from this page');
    });

    it('offers exactly the three genders the database allows, plus "unset"', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Edit profile')!.click();
      await settle(harness);

      const options = Array.from(
        dom().querySelectorAll<HTMLOptionElement>('#gender option'),
      ).map((o) => o.value);
      expect(options).toEqual(['', 'MALE', 'FEMALE', 'OTHER']);
    });

    /**
     * ASSERTED ON THE RENDERED OPTION, not the control's value — `[value]` on a
     * select whose options come from `@for` is applied before they exist, which
     * has now bitten three times (v11.19, v11.34).
     */
    it('preselects the stored gender on the rendered option', async () => {
      const { harness, dom } = await open(profile({ gender: 'FEMALE' }));

      button(dom(), 'Edit profile')!.click();
      await settle(harness);

      expect(dom().querySelector<HTMLSelectElement>('#gender')!.value).toBe('FEMALE');
    });

    it('turns the stored nulls into empty boxes rather than the text "null"', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Edit profile')!.click();
      await settle(harness);

      expect(dom().querySelector<HTMLInputElement>('#phone')!.value).toBe('');
      expect(dom().querySelector<HTMLInputElement>('#dateOfBirth')!.value).toBe('');
      expect(dom().querySelector<HTMLInputElement>('#avatarUrl')!.value).toBe('');
    });

    it('PUTs a full replace, sending an emptied phone through as ""', async () => {
      const { harness, dom } = await open(profile({ phone: '0900000001' }));

      button(dom(), 'Edit profile')!.click();
      await settle(harness);
      set(dom(), '#phone', '');
      set(dom(), '#fullName', 'Probe Renamed');
      button(dom(), 'Save changes')!.click();
      await settle(harness);

      const put = http.match((r) => r.url === PROFILE.me && r.method === 'PUT');
      expect(put.length).toBe(1);
      const body = put[0].request.body as Record<string, unknown>;
      /* "" means CLEARED — the server's own blankToNull. Omitting it is a 400. */
      expect(body['phone']).toBe('');
      expect(body['fullName']).toBe('Probe Renamed');
      expect('email' in body).toBe(false);
      put[0].flush(profile({ fullName: 'Probe Renamed' }));
    });

    it('sends null rather than "" for an unset date and gender', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Edit profile')!.click();
      await settle(harness);
      set(dom(), '#fullName', 'Still Probe');
      button(dom(), 'Save changes')!.click();
      await settle(harness);

      const put = http.match((r) => r.url === PROFILE.me && r.method === 'PUT');
      const body = put[0].request.body as Record<string, unknown>;
      /*
       * '' WOULD BE A 400 FOR BOTH. dateOfBirth is a LocalDate and gender an
       * enum, so an empty string fails Jackson before validation — and the
       * gender case comes back MALFORMED_REQUEST with no fieldErrors, which no
       * form could display against a field.
       */
      expect(body['dateOfBirth']).toBeNull();
      expect(body['gender']).toBeNull();
      put[0].flush(profile());
    });

    it('refuses to submit a malformed phone without asking the server', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Edit profile')!.click();
      await settle(harness);
      set(dom(), '#phone', '12345');
      button(dom(), 'Save changes')!.click();
      await settle(harness);

      expect(http.match((r) => r.url === PROFILE.me && r.method === 'PUT').length).toBe(0);
    });

    it('puts a server fieldError on the field it names', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Edit profile')!.click();
      await settle(harness);
      set(dom(), '#fullName', 'X');
      set(dom(), '#dateOfBirth', '2099-01-01');
      button(dom(), 'Save changes')!.click();
      await settle(harness);

      const put = http.match((r) => r.url === PROFILE.me && r.method === 'PUT');
      put[0].flush(
        {
          status: 400,
          code: 'VALIDATION_FAILED',
          message: 'One or more fields are invalid.',
          fieldErrors: [{ field: 'dateOfBirth', message: 'Date of birth must be in the past' }],
        },
        { status: 400, statusText: 'Bad Request' },
      );
      await settle(harness);

      expect(dom().textContent).toContain('Date of birth must be in the past');
      /* It landed on the field, so there is no banner duplicating it. */
      expect(dom().querySelector('.alert-danger')).toBeNull();
    });

    it('banners a MALFORMED_REQUEST, which carries no fieldErrors at all', async () => {
      const { harness, dom } = await open();

      button(dom(), 'Edit profile')!.click();
      await settle(harness);
      set(dom(), '#fullName', 'X');
      button(dom(), 'Save changes')!.click();
      await settle(harness);

      const put = http.match((r) => r.url === PROFILE.me && r.method === 'PUT');
      put[0].flush(
        {
          status: 400,
          code: 'MALFORMED_REQUEST',
          message: 'The request could not be processed as sent.',
        },
        { status: 400, statusText: 'Bad Request' },
      );
      await settle(harness);

      expect(dom().querySelector('.alert-danger')!.textContent).toContain(
        'could not be processed',
      );
    });
  });

  // =========================================================================
  // the address book
  // =========================================================================

  describe('the address book', () => {
    it('invites a first address when there are none', async () => {
      const { dom } = await open(profile(), []);

      expect(dom().textContent).toContain('no saved addresses');
      expect(button(dom(), 'Add an address')).toBeDefined();
    });

    it('badges the default and offers no way to unset it', async () => {
      const { dom } = await open(profile(), [address({ isDefault: true })]);

      expect(dom().querySelector('.badge')!.textContent).toContain('Default');
      /*
       * NO DEMOTE CONTROL. `isDefault: false` on the current default is
       * deliberately ignored — probed: sent false, came back true — so a toggle
       * would report success and change nothing.
       */
      expect(button(dom(), 'Make default')).toBeUndefined();
      expect(dom().querySelector('input[type="checkbox"]')).toBeNull();
    });

    it('offers "Make default" only on the ones that are not', async () => {
      const { dom } = await open(profile(), [
        address({ isDefault: true }),
        address({ id: ID2, recipientName: 'Bravo', isDefault: false }),
      ]);

      expect(
        dom().querySelectorAll('button').length > 0 && button(dom(), 'Make default'),
      ).toBeDefined();
      const promotes = Array.from(dom().querySelectorAll<HTMLButtonElement>('button')).filter(
        (b) => b.textContent?.trim() === 'Make default',
      );
      expect(promotes.length).toBe(1);
    });

    it('promotes by PUTting the whole address with isDefault true', async () => {
      const { harness, dom } = await open(profile(), [
        address({ isDefault: true }),
        address({ id: ID2, recipientName: 'Bravo', isDefault: false }),
      ]);

      button(dom(), 'Make default')!.click();
      await settle(harness);

      const put = http.match((r) => r.url === ADDRESS.myAddress(ID2) && r.method === 'PUT');
      expect(put.length).toBe(1);
      expect((put[0].request.body as Record<string, unknown>)['isDefault']).toBe(true);
      put[0].flush(address({ id: ID2, isDefault: true }));
    });

    /**
     * RE-READ, NOT A LOCAL PATCH. Promoting one DEMOTES another, and the row
     * that was clicked cannot see that happen — so a page that updated itself
     * from the response would show two defaults.
     */
    it('RE-READS the list after promoting, because another row was demoted', async () => {
      const { harness, dom } = await open(profile(), [
        address({ isDefault: true }),
        address({ id: ID2, recipientName: 'Bravo', isDefault: false }),
      ]);

      button(dom(), 'Make default')!.click();
      await settle(harness);
      http
        .match((r) => r.url === ADDRESS.myAddress(ID2) && r.method === 'PUT')[0]
        .flush(address({ id: ID2, isDefault: true }));
      await settle(harness);

      const reread = http.match((r) => r.url === ADDRESS.myAddresses && r.method === 'GET');
      expect(reread.length).toBe(1);
      reread[0].flush([
        address({ isDefault: false }),
        address({ id: ID2, recipientName: 'Bravo', isDefault: true }),
      ]);
      await settle(harness);

      expect(dom().querySelectorAll('.badge').length).toBe(1);
    });

    /**
     * Deleting the default PROMOTES another — probed. So the list must be
     * re-read; splicing the row out locally leaves a book with no default while
     * the server has one. TASK-064 shipped exactly this bug for product images.
     */
    it('RE-READS the list after a delete, because the default may have moved', async () => {
      const { harness, dom } = await open(profile(), [
        address({ isDefault: true }),
        address({ id: ID2, recipientName: 'Bravo', isDefault: false }),
      ]);

      Array.from(dom().querySelectorAll<HTMLButtonElement>('button'))
        .find((b) => b.textContent?.trim() === 'Delete')!
        .click();
      await settle(harness);

      http
        .match((r) => r.url === ADDRESS.myAddress(ID1) && r.method === 'DELETE')[0]
        .flush(null);
      await settle(harness);

      const reread = http.match((r) => r.url === ADDRESS.myAddresses && r.method === 'GET');
      expect(reread.length).toBe(1);
      reread[0].flush([address({ id: ID2, recipientName: 'Bravo', isDefault: true })]);
      await settle(harness);

      expect(dom().textContent).toContain('Bravo');
      expect(dom().querySelectorAll('.badge').length).toBe(1);
    });

    /**
     * A SECOND DELETE IS A 404, NOT A NO-OP — probed, the same non-idempotence
     * the wishlist carries (v11.36). Reporting a failure for work already done
     * is worse than silence.
     */
    it('answers a delete-404 with a silent re-read, not an error', async () => {
      const { harness, dom } = await open(profile(), [address()]);

      Array.from(dom().querySelectorAll<HTMLButtonElement>('button'))
        .find((b) => b.textContent?.trim() === 'Delete')!
        .click();
      await settle(harness);

      http
        .match((r) => r.url === ADDRESS.myAddress(ID1) && r.method === 'DELETE')[0]
        .flush(
          { status: 404, code: 'RESOURCE_NOT_FOUND', message: `Address not found: ${ID1}` },
          { status: 404, statusText: 'Not Found' },
        );
      await settle(harness);

      const reread = http.match((r) => r.url === ADDRESS.myAddresses && r.method === 'GET');
      expect(reread.length).toBe(1);
      reread[0].flush([]);
      await settle(harness);

      expect(dom().querySelector('.alert-danger')).toBeNull();
      expect(dom().textContent).toContain('no saved addresses');
    });

    it('surfaces a real delete failure', async () => {
      const { harness, dom } = await open(profile(), [address()]);

      Array.from(dom().querySelectorAll<HTMLButtonElement>('button'))
        .find((b) => b.textContent?.trim() === 'Delete')!
        .click();
      await settle(harness);

      http
        .match((r) => r.url === ADDRESS.myAddress(ID1) && r.method === 'DELETE')[0]
        .flush(
          { status: 500, code: 'INTERNAL', message: 'The address could not be removed.' },
          { status: 500, statusText: 'Server Error' },
        );
      await settle(harness);

      expect(dom().querySelector('.alert-danger')!.textContent).toContain(
        'could not be removed',
      );
    });
  });

  // =========================================================================
  // the address form
  // =========================================================================

  describe('the address form', () => {
    /** Answers the cascade's three requests, in order. */
    async function openCascade(harness: { detectChanges: () => void }, forProvince = '01') {
      await settle(harness);
      for (const request of http.match((r) => r.url === ADDRESS.countries)) {
        request.flush([{ code: 'VN', name: 'Vietnam', phoneCode: '+84' }]);
      }
      await settle(harness);
      for (const request of http.match((r) => r.url === ADDRESS.provinces('VN'))) {
        request.flush([
          { code: '01', name: 'Ha Noi', type: 'Thanh pho' },
          { code: '79', name: 'Ho Chi Minh City', type: 'Thanh pho' },
        ]);
      }
      await settle(harness);
      for (const request of http.match((r) => r.url === ADDRESS.wards(forProvince))) {
        request.flush([
          { code: '900101', name: 'DEV Ward Alpha (Ha Noi)', type: 'DEV-FIXTURE' },
          { code: '900102', name: 'DEV Ward Bravo (Ha Noi)', type: 'DEV-FIXTURE' },
        ]);
      }
      await settle(harness);
    }

    it('fetches the countries when the form opens — the defect TASK-128 found', async () => {
      const { harness, dom } = await open(profile(), []);

      button(dom(), 'Add an address')!.click();
      await settle(harness);

      /*
       * TASK-128 shipped a form whose dropdowns were all empty because nothing
       * had fetched the countries: it rendered, nothing errored, and the
       * cascade could not start. This asserts the first request exists.
       */
      expect(http.match((r) => r.url === ADDRESS.countries).length).toBe(1);
    });

    /**
     * AND THAT THE ANSWER REACHES THE DOM, which asserting the request does
     * not. A break probe dropped `countries.set(...)` while leaving the call in
     * place and nothing failed: the control was patched with 'VN', provinces
     * were fetched, and the <select> rendered with only "Choose…" in it. The
     * request is not the behaviour — the rendered option is.
     */
    it('RENDERS the country it fetched, not merely requests it', async () => {
      const { harness, dom } = await open(profile(), []);

      button(dom(), 'Add an address')!.click();
      await openCascade(harness);

      const options = Array.from(
        dom().querySelectorAll<HTMLOptionElement>('#countryCode option'),
      ).map((o) => o.value);
      expect(options).toEqual(['', 'VN']);
      expect(dom().querySelector<HTMLSelectElement>('#countryCode')!.value).toBe('VN');
      /* And the province list it unlocked. */
      expect(
        Array.from(dom().querySelectorAll<HTMLOptionElement>('#provinceCode option')).length,
      ).toBe(3);
    });

    /**
     * THE LOAD-BEARING HALF OF THE EDIT CHAIN is the FETCH order, not the patch
     * order — a distinction a break probe forced.
     *
     * Patching all three codes up front turned out to be harmless: these are
     * `formControlName` selects, and Angular's SelectControlValueAccessor
     * re-applies the control's value as each option registers. So the
     * `[value]`-before-`@for` trap recorded in v11.19 and v11.34 does NOT
     * apply to a reactive-forms select; it applies to `[value]` on the select
     * element, which is a one-shot attribute binding.
     *
     * What cannot be reordered is this: the ward list is per-province, so the
     * province must be known before the wards can be asked for. That is what
     * this pins.
     */
    it('asks for the wards of the ADDRESS’s province, not of a default', async () => {
      const { harness, dom } = await open(
        profile(),
        [address({ provinceCode: '79', provinceName: 'Ho Chi Minh City' })],
      );

      button(dom(), 'Edit')!.click();
      await settle(harness);
      for (const request of http.match((r) => r.url === ADDRESS.countries)) {
        request.flush([{ code: 'VN', name: 'Vietnam', phoneCode: '+84' }]);
      }
      await settle(harness);
      for (const request of http.match((r) => r.url === ADDRESS.provinces('VN'))) {
        request.flush([
          { code: '01', name: 'Ha Noi', type: 'Thanh pho' },
          { code: '79', name: 'Ho Chi Minh City', type: 'Thanh pho' },
        ]);
      }
      await settle(harness);

      /* 79, because that is the address's — not 01, the first in the list. */
      expect(http.match((r) => r.url === ADDRESS.wards('79')).length).toBe(1);
      expect(http.match((r) => r.url === ADDRESS.wards('01')).length).toBe(0);
    });

    it('asks for three tiers and never a fourth', async () => {
      const { harness, dom } = await open(profile(), []);

      button(dom(), 'Add an address')!.click();
      await openCascade(harness);

      /* No district tier exists — abolished in 2025, dropped in V2 (v7.2). */
      expect(dom().querySelector('#districtCode')).toBeNull();
      expect(dom().textContent?.toLowerCase()).not.toContain('district');
      expect(dom().querySelector('#countryCode')).not.toBeNull();
      expect(dom().querySelector('#provinceCode')).not.toBeNull();
      expect(dom().querySelector('#wardCode')).not.toBeNull();
    });

    it('PARSES the codes into numbers on the way out', async () => {
      const { harness, dom } = await open(profile(), []);

      button(dom(), 'Add an address')!.click();
      await openCascade(harness);
      set(dom(), '#recipientName', 'Alpha Recipient');
      set(dom(), '#addressPhone', '0900000001');
      set(dom(), '#line1', '1 Alpha Street');
      set(dom(), '#provinceCode', '01');
      await openCascade(harness);
      set(dom(), '#wardCode', '900101');
      button(dom(), 'Save address')!.click();
      await settle(harness);

      const post = http.match((r) => r.url === ADDRESS.myAddresses && r.method === 'POST');
      expect(post.length).toBe(1);
      const body = post[0].request.body as Record<string, unknown>;
      /* Asserted on the TYPE: both read as 1 once Jackson has coerced them. */
      expect(typeof body['provinceCode']).toBe('number');
      expect(typeof body['wardCode']).toBe('number');
      expect(body['wardCode']).toBe(900101);
      post[0].flush(address());
    });

    /**
     * THE KAFKA WINDOW REACHES THE ADDRESS ENDPOINTS TOO, which is the part
     * nothing recorded before: probed, `POST /me/addresses` answers 404
     * "Customer profile not found" until the consumer has caught up, while
     * `GET /me/addresses` already answers 200 [].
     */
    it('reads a CREATE 404 as the account still being set up, not a missing address', async () => {
      const { harness, dom } = await open(profile(), []);

      button(dom(), 'Add an address')!.click();
      await openCascade(harness);
      set(dom(), '#recipientName', 'Alpha Recipient');
      set(dom(), '#addressPhone', '0900000001');
      set(dom(), '#line1', '1 Alpha Street');
      set(dom(), '#provinceCode', '01');
      await openCascade(harness);
      set(dom(), '#wardCode', '900101');
      button(dom(), 'Save address')!.click();
      await settle(harness);

      http
        .match((r) => r.url === ADDRESS.myAddresses && r.method === 'POST')[0]
        .flush(
          {
            status: 404,
            code: 'RESOURCE_NOT_FOUND',
            message: 'Customer profile not found: abc',
          },
          { status: 404, statusText: 'Not Found' },
        );
      await settle(harness);

      expect(dom().textContent).toContain('still being set up');
      expect(dom().textContent).not.toContain('Address not found');
    });

    it('preselects all three dropdowns when editing, after their options exist', async () => {
      const { harness, dom } = await open(profile(), [address()]);

      button(dom(), 'Edit')!.click();
      await openCascade(harness);

      /*
       * ASSERTED ON THE RENDERED VALUE. The codes arrive as padded strings
       * ("01") and the lists hand out the same strings, so they match — but the
       * ORDER matters: patching before `@for` has rendered the options leaves
       * the first option showing while the control holds the right code
       * (v11.19, v11.34). Reading the select's value proves the option exists.
       */
      expect(dom().querySelector<HTMLSelectElement>('#countryCode')!.value).toBe('VN');
      expect(dom().querySelector<HTMLSelectElement>('#provinceCode')!.value).toBe('01');
      expect(dom().querySelector<HTMLSelectElement>('#wardCode')!.value).toBe('900101');
    });

    it('PUTs rather than POSTs when editing, and preserves the default flag', async () => {
      const { harness, dom } = await open(profile(), [address({ isDefault: true })]);

      button(dom(), 'Edit')!.click();
      await openCascade(harness);
      set(dom(), '#line1', '9 Changed Street');
      button(dom(), 'Save address')!.click();
      await settle(harness);

      const put = http.match((r) => r.url === ADDRESS.myAddress(ID1) && r.method === 'PUT');
      expect(put.length).toBe(1);
      expect(http.match((r) => r.url === ADDRESS.myAddresses && r.method === 'POST').length).toBe(
        0,
      );
      const body = put[0].request.body as Record<string, unknown>;
      expect(body['line1']).toBe('9 Changed Street');
      /* Sending false would be ignored on the default and a silent no-op elsewhere. */
      expect(body['isDefault']).toBe(true);
      put[0].flush(address({ line1: '9 Changed Street' }));
    });

    it('routes HIERARCHY_MISMATCH to a banner — it has no fieldErrors', async () => {
      const { harness, dom } = await open(profile(), [address()]);

      button(dom(), 'Edit')!.click();
      await openCascade(harness);
      button(dom(), 'Save address')!.click();
      await settle(harness);

      http
        .match((r) => r.url === ADDRESS.myAddress(ID1) && r.method === 'PUT')[0]
        .flush(
          {
            status: 400,
            code: 'HIERARCHY_MISMATCH',
            message: 'Ward 900101 belongs to province 1, not 79',
          },
          { status: 400, statusText: 'Bad Request' },
        );
      await settle(harness);

      expect(dom().querySelector('.alert-danger')!.textContent).toContain(
        'belongs to province 1',
      );
    });

    it('RE-READS after a save rather than appending the response', async () => {
      const { harness, dom } = await open(profile(), []);

      button(dom(), 'Add an address')!.click();
      await openCascade(harness);
      set(dom(), '#recipientName', 'Alpha Recipient');
      set(dom(), '#addressPhone', '0900000001');
      set(dom(), '#line1', '1 Alpha Street');
      set(dom(), '#provinceCode', '01');
      await openCascade(harness);
      set(dom(), '#wardCode', '900101');
      button(dom(), 'Save address')!.click();
      await settle(harness);

      http
        .match((r) => r.url === ADDRESS.myAddresses && r.method === 'POST')[0]
        .flush(address());
      await settle(harness);

      /*
       * THE FIRST ADDRESS BECOMES THE DEFAULT WHATEVER WAS SENT — probed, sent
       * false and it came back true — so the list is authoritative and the
       * page re-reads it.
       */
      const reread = http.match((r) => r.url === ADDRESS.myAddresses && r.method === 'GET');
      expect(reread.length).toBe(1);
      reread[0].flush([address({ isDefault: true })]);
      await settle(harness);

      expect(dom().querySelector('.badge')!.textContent).toContain('Default');
    });

    it('does not submit an incomplete address', async () => {
      const { harness, dom } = await open(profile(), []);

      button(dom(), 'Add an address')!.click();
      await openCascade(harness);
      set(dom(), '#recipientName', 'Alpha Recipient');
      button(dom(), 'Save address')!.click();
      await settle(harness);

      expect(http.match((r) => r.url === ADDRESS.myAddresses && r.method === 'POST').length).toBe(
        0,
      );
    });
  });
});
