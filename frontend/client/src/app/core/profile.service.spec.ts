import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ProfileService } from './profile.service';
import { CustomerProfile } from './profile.types';
import { PROFILE } from './api.config';

/** The live payload for a freshly registered customer — four nulls. */
const FRESH: CustomerProfile = {
  id: '01a20c24-8f41-7e05-b825-a998fd5f1341',
  email: 'probe131@example.com',
  fullName: 'Probe One Three One',
  phone: null,
  dateOfBirth: null,
  gender: null,
  avatarUrl: null,
  createdAt: '2026-11-24T06:00:53.597135Z',
  updatedAt: '2026-11-24T06:00:53.597135Z',
};

/**
 * The profile service — TASK-131.
 *
 * Every response here is one the live server actually sent.
 */
describe('ProfileService', () => {
  let service: ProfileService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(ProfileService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('reads the profile from /me and never from an id-bearing path', () => {
    service.mine().subscribe();

    const request = http.expectOne(PROFILE.me);
    expect(request.request.method).toBe('GET');
    expect(request.request.url).toContain('/api/v1/customers/me');
    /*
     * `/api/v1/customers/{customerId}` exists and answers 403 ACCESS_DENIED for
     * anyone else's id (probed). The client must never build it: there would be
     * no reason to, and it would be a second way to say whose profile this is.
     */
    expect(request.request.url).not.toMatch(/customers\/[0-9a-f-]{36}/);
    request.flush(FRESH);
  });

  it('carries the four nulls a freshly registered customer has', () => {
    let received: CustomerProfile | null = null;
    service.mine().subscribe((profile) => (received = profile));
    http.expectOne(PROFILE.me).flush(FRESH);

    expect(received!.fullName).toBe('Probe One Three One');
    expect(received!.phone).toBeNull();
    expect(received!.dateOfBirth).toBeNull();
    expect(received!.gender).toBeNull();
    expect(received!.avatarUrl).toBeNull();
  });

  describe('update', () => {
    it('PUTs a FULL replace, with no id and no email in the body', () => {
      service
        .update({
          fullName: 'Probe Renamed',
          phone: '0900000009',
          dateOfBirth: '1990-05-17',
          gender: 'OTHER',
          avatarUrl: '',
        })
        .subscribe();

      const request = http.expectOne(PROFILE.me);
      expect(request.request.method).toBe('PUT');
      /*
       * THE SHAPE IS THE GUARANTEE. No id (the token's subject) and no email
       * (not an updatable field at all), so there is nothing here a caller
       * could alter to write someone else's profile — the same argument
       * CheckoutRequest makes about price.
       */
      expect(Object.keys(request.request.body as object).sort()).toEqual([
        'avatarUrl',
        'dateOfBirth',
        'fullName',
        'gender',
        'phone',
      ]);
      request.flush(FRESH);
    });

    it('sends an EMPTY phone through rather than omitting it — empty means cleared', () => {
      service
        .update({
          fullName: 'Probe Renamed',
          phone: '',
          dateOfBirth: null,
          gender: null,
          avatarUrl: '',
        })
        .subscribe();

      /* CAPTURED ONCE: expectOne CONSUMES what it returns (v11.33). */
      const request = http.expectOne(PROFILE.me);
      const body = request.request.body as Record<string, unknown>;
      /*
       * The server's helper is literally named `blankToNull` — "an empty phone
       * or avatar from a form means 'cleared', not 'empty string'" — and probed:
       * phone "" came back null. Omitting the key instead would be a 400.
       */
      expect(body['phone']).toBe('');
      expect('phone' in body).toBe(true);
      request.flush(FRESH);
    });

    it('sends a plain date, never an instant', () => {
      service
        .update({
          fullName: 'A',
          phone: '',
          dateOfBirth: '1990-05-17',
          gender: null,
          avatarUrl: '',
        })
        .subscribe();

      const request = http.expectOne(PROFILE.me);
      const body = request.request.body as Record<string, unknown>;
      /* LocalDate: 'YYYY-MM-DD', no time, no zone. toISOString() is a 400. */
      expect(body['dateOfBirth']).toBe('1990-05-17');
      expect(String(body['dateOfBirth'])).not.toContain('T');
      request.flush(FRESH);
    });
  });

  describe('isNotReady', () => {
    function failure(status: number, code: string) {
      return new HttpErrorResponse({
        status,
        statusText: 'Error',
        error: { status, code, message: 'Customer profile not found' },
      });
    }

    /**
     * THE KAFKA WINDOW, which this service exists to name. Probed: 404 at
     * t=1.58s after registration, 200 at t=2.05s. Treating it as a plain 404
     * would tell a shopper who just registered that they have no account.
     */
    it('recognises the 404 the CustomerRegistered consumer leaves behind', () => {
      expect(service.isNotReady(failure(404, 'RESOURCE_NOT_FOUND'))).toBe(true);
    });

    it('does not claim any other failure is the window', () => {
      expect(service.isNotReady(failure(403, 'ACCESS_DENIED'))).toBe(false);
      expect(service.isNotReady(failure(500, 'INTERNAL'))).toBe(false);
      expect(service.isNotReady(failure(404, 'ENDPOINT_NOT_FOUND'))).toBe(false);
      expect(service.isNotReady(new Error('offline'))).toBe(false);
      expect(service.isNotReady(null)).toBe(false);
    });
  });

  it('talks to the gateway only', () => {
    expect(PROFILE.me).not.toMatch(/:809[1-9]/);
    expect(PROFILE.me).toContain('/api/v1/customers/me');
  });
});
