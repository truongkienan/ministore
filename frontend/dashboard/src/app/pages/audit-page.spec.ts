import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_BASE_URL } from '../core/api.config';
import { AuditEntry, AuditPage as AuditPageResponse } from '../core/audit.service';
import { PermissionService } from '../core/permission.service';
import { AuditPage } from './audit-page';

const AUDIT = `${API_BASE_URL}/api/v1/internal/audit-logs`;

function entry(overrides: Partial<AuditEntry> = {}): AuditEntry {
  return {
    id: 'a-1',
    actorId: 'u-1',
    actorUsername: 'admin',
    action: 'ROLE_CREATED',
    resourceType: 'Role',
    resourceId: 'r-1',
    beforeState: null,
    afterState: { name: 'SUPPORT_LEAD', system: false },
    ipAddress: '127.0.0.1',
    userAgent: 'curl/8.0',
    createdAt: '2026-11-19T09:00:00Z',
    ...overrides,
  };
}

function response(items: AuditEntry[], totalPages = 1, totalItems = items.length): AuditPageResponse {
  return { items, page: 0, size: 50, totalItems, totalPages };
}

/**
 * The audit log viewer — TASK-145.
 *
 * TWO THINGS THESE TESTS GUARD THAT NOTHING ELSE WOULD.
 *
 * The response shape differs from every other paged endpoint in the project —
 * `items`/`totalItems` rather than `content`/`totalElements` — so a test that
 * fed the usual shape would pass against a page reading the wrong keys, and the
 * result would be an empty table with no error anywhere.
 *
 * And the page is READ-ONLY by design: the controller's comment says "a trail
 * an administrator can edit is not an audit trail", so the absence of every
 * mutating control is a property worth asserting rather than an accident of
 * not having built one.
 */
describe('AuditPage', () => {
  let fixture: ComponentFixture<AuditPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;

  /** Matched by path, since HttpParams keeps the query out of request.url. */
  function searchRequest() {
    return http.expectOne((candidate) => candidate.url === AUDIT);
  }

  async function render(options: { permissions?: string[]; items?: AuditEntry[] } = {}) {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });

    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(options.permissions ?? ['audit:read']);

    fixture = TestBed.createComponent(AuditPage);
    fixture.detectChanges();

    searchRequest().flush(response(options.items ?? [entry()]));
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  }

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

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

  describe('the listing', () => {
    /**
     * THE SHAPE TEST. This endpoint returns `items`, not `content` — reading
     * the wrong key gives an empty table and no error at all.
     */
    it('reads the items key this endpoint actually returns', async () => {
      await render();

      expect(dom.textContent).toContain('ROLE_CREATED');
      expect(dom.textContent).toContain('admin');
      expect(dom.textContent).toContain('1 entry');
    });

    it('shows the target type and id', async () => {
      await render();

      expect(dom.querySelector('.badge-light')?.textContent?.trim()).toBe('Role');
      expect(dom.textContent).toContain('r-1');
    });

    /**
     * No actor is a real case rather than missing data: a failed login records
     * the username that was tried and no actor id.
     */
    it('labels an entry with no actor as system', async () => {
      await render({ items: [entry({ actorUsername: null, actorId: null, action: 'LOGIN_FAILED' })] });

      expect(dom.textContent).toContain('system');
    });

    it('pluralises the count', async () => {
      await render({ items: [entry(), entry({ id: 'a-2' })] });

      expect(dom.textContent).toContain('2 entries');
    });

    it('explains an empty result', async () => {
      await render({ items: [] });

      expect(dom.textContent).toContain('No entries match those filters.');
    });
  });

  describe('filters', () => {
    /** The four the task names, all server-side. */
    it('sends actor, action and target to the server', async () => {
      await render();

      setInput('#auditActor', 'alice');
      setInput('#auditAction', 'USER_SUSPENDED');
      setInput('#auditTarget', 'InternalUser');
      buttonLabelled('Search')!.click();

      const request = searchRequest();
      expect(request.request.params.get('actor')).toBe('alice');
      expect(request.request.params.get('action')).toBe('USER_SUSPENDED');
      // resourceType, named as the API names it, is TASK-145's addition.
      expect(request.request.params.get('resourceType')).toBe('InternalUser');
      request.flush(response([]));
    });

    /**
     * A date input gives yyyy-MM-dd and the endpoint takes an Instant. The TO
     * bound must cover the whole day, because the query compares createdAt <
     * :to and "to 19 November" includes the 19th.
     */
    it('turns the date range into instants covering whole days', async () => {
      await render();

      setInput('#auditFrom', '2026-11-01');
      setInput('#auditTo', '2026-11-19');
      buttonLabelled('Search')!.click();

      const request = searchRequest();
      expect(request.request.params.get('from')).toBe('2026-11-01T00:00:00Z');
      expect(request.request.params.get('to')).toBe('2026-11-19T23:59:59Z');
      request.flush(response([]));
    });

    it('omits blank filters rather than sending empty strings', async () => {
      await render();

      buttonLabelled('Search')!.click();

      const request = searchRequest();
      expect(request.request.params.has('actor')).toBe(false);
      expect(request.request.params.has('action')).toBe(false);
      expect(request.request.params.has('resourceType')).toBe(false);
      expect(request.request.params.has('from')).toBe(false);
      request.flush(response([]));
    });

    it('clears every filter and searches again', async () => {
      await render();

      setInput('#auditActor', 'alice');
      buttonLabelled('Clear')!.click();

      const request = searchRequest();
      expect(request.request.params.has('actor')).toBe(false);
      expect(dom.querySelector<HTMLInputElement>('#auditActor')!.value).toBe('');
      request.flush(response([]));
    });

    it('pages through results', async () => {
      await render();
      buttonLabelled('Search')!.click();
      searchRequest().flush(response([entry()], 3, 120));
      fixture.detectChanges();

      buttonLabelled('Next')!.click();

      const request = searchRequest();
      expect(request.request.params.get('page')).toBe('1');
      request.flush(response([entry()], 3, 120));
    });
  });

  describe('the state snapshots', () => {
    it('expands an entry to show before and after', async () => {
      await render();

      buttonLabelled('What changed')!.click();
      fixture.detectChanges();

      expect(dom.textContent).toContain('Before');
      expect(dom.textContent).toContain('After');

      // The SECOND pre is the after state; the first is Before, which is null
      // on this fixture and renders as a dash. The first version of this
      // assertion took querySelector('pre') and got the dash.
      const blocks = Array.from(dom.querySelectorAll('pre'));
      expect(blocks.length).toBe(2);
      // Pretty-printed, so the key appears on its own line.
      expect(blocks[1].textContent).toContain('SUPPORT_LEAD');
    });

    it('collapses again', async () => {
      await render();

      buttonLabelled('What changed')!.click();
      fixture.detectChanges();
      buttonLabelled('Hide')!.click();
      fixture.detectChanges();

      expect(dom.querySelector('pre')).toBeNull();
    });

    /**
     * Many entries have nothing to expand — a LOGIN_SUCCEEDED records who and
     * when and no before or after. A control that reveals nothing is worse
     * than none.
     */
    it('offers no control when there is no state to show', async () => {
      await render({
        items: [entry({ action: 'LOGIN_SUCCEEDED', beforeState: null, afterState: null })],
      });

      expect(buttonLabelled('What changed')).toBeUndefined();
    });

    it('shows a dash for an absent before state', async () => {
      await render();

      buttonLabelled('What changed')!.click();
      fixture.detectChanges();

      const blocks = Array.from(dom.querySelectorAll('pre')).map((pre) => pre.textContent?.trim());
      expect(blocks[0]).toBe('—');
    });

    it('names the actor, time and origin of the change', async () => {
      await render();

      buttonLabelled('What changed')!.click();
      fixture.detectChanges();

      expect(dom.textContent).toContain('127.0.0.1');
      expect(dom.textContent).toContain('curl/8.0');
    });
  });

  /**
   * READ-ONLY BY DESIGN, and asserted rather than assumed. The controller's
   * comment: "a trail an administrator can edit is not an audit trail."
   */
  it('offers no way to change or remove an entry', async () => {
    await render();

    expect(buttonLabelled('Delete')).toBeUndefined();
    expect(buttonLabelled('Edit')).toBeUndefined();

    // The only form on the page is the filter form. Asserted by its own input
    // rather than by a form[formGroup] selector — [formGroup] is a property
    // binding Angular consumes, so it is never an attribute in the DOM, and
    // the first version of this line matched nothing and read as a failure.
    expect(dom.querySelector('#auditAction')).toBeTruthy();
    expect(dom.textContent).toContain('cannot be edited or deleted');
  });

  it('explains a refused search', async () => {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(['user:read']);

    fixture = TestBed.createComponent(AuditPage);
    fixture.detectChanges();
    searchRequest().flush({ message: 'nope' }, { status: 403, statusText: 'Forbidden' });
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;

    expect(dom.querySelector('.alert-danger')?.textContent).toContain('nope');
  });
});
