import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { AddressService } from './address.service';
import { ADDRESS } from './api.config';

/**
 * The hierarchy and the address book — TASK-128.
 *
 * Every response here is the live one, including the two details that bite:
 * the list endpoints return canonical zero-padded code STRINGS while the ward
 * resolve endpoint returns the same values as NUMBERS, and the dev fixture's
 * wards announce themselves with `type: "DEV-FIXTURE"`.
 */
describe('AddressService', () => {
  let service: AddressService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(AddressService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  /**
   * THREE TIERS, NOT FOUR. The task description asks for a district dropdown;
   * the tier was abolished by Vietnam's 2025 reform and dropped in
   * address-service's V2 (v7.2), so there is no endpoint to call.
   */
  it('exposes exactly three hierarchy levels', () => {
    const paths = [ADDRESS.countries, ADDRESS.provinces('VN'), ADDRESS.wards('01')];

    expect(paths[0]).toContain('/addresses/countries');
    expect(paths[1]).toContain('/addresses/countries/VN/provinces');
    expect(paths[2]).toContain('/addresses/provinces/01/wards');
    for (const path of paths) {
      expect(path).not.toContain('district');
    }
  });

  it('reads the countries', () => {
    service.countries().subscribe();

    const request = http.expectOne(ADDRESS.countries);
    expect(request.request.method).toBe('GET');
    request.flush([{ code: 'VN', name: 'Vietnam', phoneCode: '+84' }]);
  });

  it('reads a country’s provinces', () => {
    service.provinces('VN').subscribe();

    http.expectOne(ADDRESS.provinces('VN')).flush([
      { code: '01', name: 'Ha Noi', type: 'Thanh pho' },
      { code: '79', name: 'Ho Chi Minh City', type: 'Thanh pho' },
    ]);
  });

  /**
   * THE CODE IS A ZERO-PADDED STRING HERE — "01", not 1 — which is TASK-053's
   * Stage A canonical form. The ward resolve endpoint returns the same value
   * as a NUMBER, so comparing one against the other to preselect a dropdown
   * fails silently: `1 !== '01'`.
   */
  it('keeps the province code in its canonical padded form', () => {
    let codes: readonly string[] = [];
    service.provinces('VN').subscribe((list) => (codes = list.map((p) => p.code)));

    http.expectOne(ADDRESS.provinces('VN')).flush([{ code: '01', name: 'Ha Noi', type: 'x' }]);

    expect(codes).toEqual(['01']);
    expect(codes[0]).not.toBe(1 as unknown as string);
  });

  /**
   * The dev fixture's wards are marked. TASK-053's Stages B and C are blocked
   * on the published CSVs, and v9.6 records these four codes as INVENTED — so
   * `type: "DEV-FIXTURE"` is the data saying so itself.
   */
  it('reads a province’s wards, fixture marker and all', () => {
    let types: readonly string[] = [];
    service.wards('01').subscribe((list) => (types = list.map((w) => w.type)));

    http.expectOne(ADDRESS.wards('01')).flush([
      { code: '900101', name: 'DEV Ward Alpha (Ha Noi)', type: 'DEV-FIXTURE' },
    ]);

    expect(types).toEqual(['DEV-FIXTURE']);
  });

  it('encodes a code that would otherwise break the path', () => {
    expect(ADDRESS.provinces('a/b')).toContain('a%2Fb');
    expect(ADDRESS.wards('a b')).toContain('a%20b');
  });

  describe('the address book', () => {
    it('reads the caller’s own addresses', () => {
      service.myAddresses().subscribe();

      const request = http.expectOne(ADDRESS.myAddresses);
      expect(request.request.method).toBe('GET');
      expect(request.request.url).toContain('/customers/me/addresses');
      request.flush([]);
    });

    /**
     * THE CODES GO OUT AS NUMBERS and come back as padded STRINGS — probed:
     * sending `provinceCode: 1` returned `"01"`. The request declares them
     * Integer and its own comment calls the asymmetry deliberate, "because
     * Jackson coerces '00001' to 1".
     */
    it('sends numeric codes and takes padded strings back', () => {
      service
        .create({
          recipientName: 'Checkout Probe',
          phone: '0912345678',
          line1: '1 Probe Street',
          wardCode: 900101,
          provinceCode: 1,
          countryCode: 'VN',
          isDefault: true,
        })
        .subscribe();

      const request = http.expectOne(ADDRESS.myAddresses);
      expect(request.request.method).toBe('POST');
      const body = request.request.body as Record<string, unknown>;
      expect(typeof body['provinceCode']).toBe('number');
      expect(typeof body['wardCode']).toBe('number');

      request.flush({
        id: 'a1',
        recipientName: 'Checkout Probe',
        phone: '0912345678',
        line1: '1 Probe Street',
        wardCode: '900101',
        wardName: 'DEV Ward Alpha (Ha Noi)',
        provinceCode: '01',
        provinceName: 'Ha Noi',
        countryCode: 'VN',
        countryName: 'Vietnam',
        isDefault: true,
        createdAt: 'x',
        updatedAt: 'x',
      });
    });

    /**
     * NO NAMES ARE SENT. "Those are the server's to resolve from
     * address-service — taking them from the client would let a caller store
     * 'Ward 1, Hanoi' against a ward code in Da Nang."
     */
    it('sends no ward, province or country names', () => {
      service
        .create({
          recipientName: 'X',
          phone: '0912345678',
          line1: 'Y',
          wardCode: 900101,
          provinceCode: 1,
          countryCode: 'VN',
          isDefault: false,
        })
        .subscribe();

      const body = http.expectOne(ADDRESS.myAddresses).request.body as Record<string, unknown>;
      expect(Object.keys(body).sort()).toEqual([
        'countryCode',
        'isDefault',
        'line1',
        'phone',
        'provinceCode',
        'recipientName',
        'wardCode',
      ]);
    });
  });

  /** The gateway, never address-service's 8093 or customer-service's 8096. */
  /* ====================== TASK-131 ====================== */
  describe('update, delete and promote — TASK-131', () => {
    const ID = '01a20c24-9b81-7a00-9ee1-885e1089ce65';

    /** As the live server returns it: codes are canonical padded STRINGS. */
    const SAVED = {
      id: ID,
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
    };

    const BODY = {
      recipientName: 'Alpha Recipient',
      phone: '0900000001',
      line1: '1 Alpha Street',
      wardCode: 900101,
      provinceCode: 1,
      countryCode: 'VN',
      isDefault: false,
    };

    it('PUTs an update to the id-bearing path', () => {
      service.update(ID, BODY).subscribe();

      const request = http.expectOne(ADDRESS.myAddress(ID));
      expect(request.request.method).toBe('PUT');
      expect(request.request.url).toBe(`${ADDRESS.myAddresses}/${ID}`);
      request.flush(SAVED);
    });

    it('DELETEs by id', () => {
      service.remove(ID).subscribe();

      const request = http.expectOne(ADDRESS.myAddress(ID));
      expect(request.request.method).toBe('DELETE');
      request.flush(null);
    });

    it('encodes an id rather than pasting it into the path', () => {
      service.remove('a/../b').subscribe();

      const request = http.expectOne(ADDRESS.myAddress('a/../b'));
      expect(request.request.url).toContain('a%2F..%2Fb');
      expect(request.request.url).not.toContain('/a/../b');
      request.flush(null);
    });

    /**
     * THERE IS NO SET-DEFAULT ENDPOINT, so promoting is a full PUT with the
     * flag set — which is why makeDefault takes the whole address.
     */
    it('promotes by PUTting the WHOLE address back with isDefault true', () => {
      service.makeDefault({ ...SAVED, isDefault: false }).subscribe();

      const request = http.expectOne(ADDRESS.myAddress(ID));
      expect(request.request.method).toBe('PUT');
      const body = request.request.body as Record<string, unknown>;
      expect(body['isDefault']).toBe(true);
      /* A faithful replace: every required field goes, or it is a 400. */
      expect(Object.keys(body).sort()).toEqual([
        'countryCode',
        'isDefault',
        'line1',
        'phone',
        'provinceCode',
        'recipientName',
        'wardCode',
      ]);
      request.flush(SAVED);
    });

    /**
     * THE CODE TYPES CROSS OVER HERE AND NOWHERE ELSE. `AddressResponse` hands
     * back zero-padded STRINGS ("01") while `AddressRequest` declares them
     * Integer, so promoting an address means converting what was just read.
     * Asserted on the TYPE, because both read as 1 once Jackson has coerced
     * them and a string would pass a value comparison (v11.37).
     */
    it('PARSES the padded codes it was given back into numbers', () => {
      service.makeDefault(SAVED).subscribe();

      const body = http.expectOne(ADDRESS.myAddress(ID)).request.body as Record<string, unknown>;
      expect(typeof body['provinceCode']).toBe('number');
      expect(typeof body['wardCode']).toBe('number');
      expect(body['provinceCode']).toBe(1);
      expect(body['wardCode']).toBe(900101);
      /* Not "01": that only works because Jackson coerces it. */
      expect(body['provinceCode']).not.toBe('01');
    });

    it('leaves the country code a string — it is a 2-character ISO code', () => {
      service.makeDefault(SAVED).subscribe();

      const body = http.expectOne(ADDRESS.myAddress(ID)).request.body as Record<string, unknown>;
      expect(body['countryCode']).toBe('VN');
    });
  });

  it('addresses the gateway rather than a service port', () => {
    for (const url of [ADDRESS.countries, ADDRESS.provinces('VN'), ADDRESS.wards('01'), ADDRESS.myAddresses]) {
      expect(url).not.toContain('8093');
      expect(url).not.toContain('8096');
    }
  });
});
