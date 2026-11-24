import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ORDERS_PAGE_SIZE, OrderService, isOrderStatus } from './order.service';
import { ORDER_STATUSES } from './order.types';
import { CHECKOUT } from './api.config';

/**
 * The order service — TASK-130.
 *
 * TWO PROPERTIES HERE ARE WORTH MORE THAN THE REST, because both failures are
 * silent:
 *
 * `status` MUST BE OMITTED AND NEVER SENT BLANK. The parameter binds to a
 * Spring enum, so `?status=` is a 400 before any handler runs while an absent
 * parameter means "no filter" — the same rule the shop's `sort` needed, where
 * sending the default every time returned searches alphabetically with every
 * result still plausible (v11.33).
 *
 * AN UNKNOWN STATUS IS DROPPED RATHER THAN FORWARDED. Probed: `?status=NONSENSE`
 * is a 400 whose message names neither the parameter nor the allowed values, so
 * forwarding whatever sat in the URL would show a shopper an error they did not
 * cause and cannot read.
 */
describe('OrderService', () => {
  let service: OrderService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(OrderService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  /** The one request in flight, captured once — match() CONSUMES (v11.33). */
  function pending() {
    const requests = http.match(() => true);
    expect(requests.length).toBe(1);
    return requests[0].request;
  }

  describe('listMine', () => {
    it('omits status entirely when there is no filter', () => {
      service.listMine(null, 0).subscribe();

      const request = pending();
      expect(request.url).toBe(CHECKOUT.orders);
      expect(request.params.has('status')).toBe(false);
      expect(request.urlWithParams).not.toContain('status');
    });

    it('sends a known status', () => {
      service.listMine('SHIPPED', 0).subscribe();

      expect(pending().params.get('status')).toBe('SHIPPED');
    });

    it('accepts every status the server defines', () => {
      for (const status of ORDER_STATUSES) {
        service.listMine(status, 0).subscribe();
        expect(http.match(() => true)[0].request.params.get('status')).toBe(status);
      }
    });

    it('DROPS an unknown status rather than forwarding it — a 400 nobody can read', () => {
      service.listMine('NONSENSE', 0).subscribe();

      const request = pending();
      expect(request.params.has('status')).toBe(false);
      expect(request.urlWithParams).not.toContain('NONSENSE');
    });

    it('asks for the page it was given, at the server default size', () => {
      service.listMine(null, 3).subscribe();

      const request = pending();
      expect(request.params.get('page')).toBe('3');
      expect(request.params.get('size')).toBe(String(ORDERS_PAGE_SIZE));
      expect(ORDERS_PAGE_SIZE).toBe(20);
    });

    it('lets a caller override the size', () => {
      service.listMine(null, 0, 5).subscribe();

      expect(pending().params.get('size')).toBe('5');
    });

    it('returns the page body as given', () => {
      let received: unknown = null;
      service.listMine(null, 0).subscribe((page) => (received = page));

      const page = {
        content: [],
        page: 0,
        size: 20,
        totalElements: 0,
        totalPages: 0,
        first: true,
        last: true,
      };
      http.expectOne((r) => r.url === CHECKOUT.orders).flush(page);

      expect(received).toEqual(page);
    });
  });

  describe('detail and tracking', () => {
    it('reads one order under the shared /orders resource', () => {
      service.detail('abc-123').subscribe();

      expect(pending().url).toBe(`${CHECKOUT.orders}/abc-123`);
    });

    it('reads the timeline from the order it belongs to', () => {
      service.tracking('abc-123').subscribe();

      expect(pending().url).toBe(`${CHECKOUT.orders}/abc-123/tracking`);
    });

    it('encodes an id rather than pasting it into the path', () => {
      service.detail('a/../b').subscribe();

      const request = pending();
      expect(request.url).toBe(`${CHECKOUT.orders}/a%2F..%2Fb`);
      expect(request.url).not.toContain('/a/../b');
    });
  });

  describe('isOrderStatus', () => {
    it('accepts the eight the server defines and nothing else', () => {
      for (const status of ORDER_STATUSES) {
        expect(isOrderStatus(status)).toBe(true);
      }
      expect(ORDER_STATUSES.length).toBe(8);

      /*
       * CASE MATTERS. The parameter binds to a Java enum, so 'pending' and
       * 'Shipped' are 400s rather than near-misses the server tidies up.
       */
      const rejected: readonly (string | null | undefined)[] = [
        '',
        'NONSENSE',
        'pending',
        'Shipped',
        'PENDING ',
        null,
        undefined,
      ];
      for (const other of rejected) {
        expect(isOrderStatus(other)).toBe(false);
      }
    });
  });

  it('talks to the gateway only — no service port anywhere', () => {
    expect(CHECKOUT.orders).not.toMatch(/:809[1-9]/);
    expect(CHECKOUT.orders).toContain('/api/v1/orders');
  });
});
