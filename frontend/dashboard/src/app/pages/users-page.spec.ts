import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_BASE_URL } from '../core/api.config';
import { AuthService } from '../core/auth.service';
import { InternalUser, Role } from '../core/internal-users.service';
import { PermissionService } from '../core/permission.service';
import { SessionStore } from '../core/session.store';
import { ADMIN_TOKEN } from '../core/test-tokens';
import { UsersPage } from './users-page';

const USERS = `${API_BASE_URL}/api/v1/internal/users`;
const ROLES = `${API_BASE_URL}/api/v1/internal/roles`;

function user(overrides: Partial<InternalUser> = {}): InternalUser {
  return {
    id: '00000000-0000-0000-0000-000000000001',
    username: 'an.truong',
    email: 'an@ministore.local',
    fullName: 'An Truong',
    status: 'ACTIVE',
    mustChangePassword: false,
    lockedUntil: null,
    lastLoginAt: '2026-11-17T09:00:00Z',
    createdAt: '2026-10-01T09:00:00Z',
    updatedAt: '2026-11-17T09:00:00Z',
    ...overrides,
  };
}

const ROLE_LIST: Role[] = [
  { id: 'r-admin', name: 'ADMIN', description: 'Full access', system: true },
  { id: 'r-catalog', name: 'CATALOG_MANAGER', description: 'Manages products', system: true },
];

/**
 * That internal accounts are fully manageable from the dashboard — TASK-140.
 *
 * THE ACTION TESTS ASSERT WHAT WAS SENT, not just that something was. Three of
 * these endpoints are full replaces or state changes where a plausible-looking
 * request does the wrong thing: PUT /roles replaces the whole set, PUT /{id}
 * accepts only two fields, and PUT /status takes an enum with three values
 * where the UI offers two.
 */
describe('UsersPage', () => {
  let fixture: ComponentFixture<UsersPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;

  async function render(options: { permissions?: string[]; users?: InternalUser[] } = {}) {
    sessionStorage.clear();

    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });

    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(
      options.permissions ?? ['user:read', 'user:create', 'user:update'],
    );

    fixture = TestBed.createComponent(UsersPage);
    fixture.detectChanges();

    // The list and the role catalogue are requested on init, in that order.
    http.expectOne(USERS).flush(options.users ?? [user()]);
    http.expectOne(ROLES).flush(ROLE_LIST);

    // One per-user roles request follows for each row.
    for (const row of options.users ?? [user()]) {
      http.expectOne(`${USERS}/${row.id}/roles`).flush([ROLE_LIST[1]]);
    }

    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  }

  afterEach(() => {
    http.verify();
    sessionStorage.clear();
    TestBed.resetTestingModule();
  });

  /**
   * A button, searched outside the table head.
   *
   * SCOPED DELIBERATELY, because the first version was not and it found the
   * wrong thing: DataTable renders each sortable column header as a button,
   * and one of those columns is headed "Roles". So `buttonLabelled('Roles')`
   * matched the sort control, clicking it sorted the table instead of opening
   * the panel, and the test then failed waiting for a request that was never
   * going to be made. Excluding thead is what makes the label mean the action.
   */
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
    it('shows each account with its status and roles', async () => {
      await render();

      expect(dom.textContent).toContain('an.truong');
      expect(dom.textContent).toContain('An Truong');
      expect(dom.querySelector('.badge-success')?.textContent?.trim()).toBe('ACTIVE');
      expect(dom.textContent).toContain('CATALOG_MANAGER');
    });

    /**
     * Every account created here starts with must_change_password true, so a
     * row still showing it has never been signed into — worth surfacing
     * rather than leaving as an invisible field.
     */
    it('flags an account that has never signed in', async () => {
      await render({ users: [user({ mustChangePassword: true })] });

      expect(dom.textContent).toContain('password change pending');
    });

    /** There is no user:delete permission and no DELETE endpoint. */
    it('offers no way to delete an account, and says why', async () => {
      await render();

      expect(buttonLabelled('Delete')).toBeUndefined();
      expect(dom.textContent).toContain('cannot be deleted');
    });
  });

  describe('permissions', () => {
    /**
     * TASK-139's directive, first real caller. The route guard checked
     * user:read to get here; it did not check user:create or user:update, so
     * a read-only account must see the directory and no buttons — rather than
     * buttons that 403.
     */
    it('hides every action from an account holding only user:read', async () => {
      await render({ permissions: ['user:read'] });

      expect(dom.textContent).toContain('an.truong');
      expect(buttonLabelled('New account')).toBeUndefined();
      expect(buttonLabelled('Edit')).toBeUndefined();
      expect(buttonLabelled('Roles')).toBeUndefined();
      expect(buttonLabelled('Suspend')).toBeUndefined();
    });

    it('shows create only with user:create', async () => {
      await render({ permissions: ['user:read', 'user:update'] });

      expect(buttonLabelled('New account')).toBeUndefined();
      expect(buttonLabelled('Edit')).toBeDefined();
    });
  });

  describe('creating an account', () => {
    it('posts the four fields the server expects', async () => {
      await render();

      buttonLabelled('New account')!.click();
      fixture.detectChanges();

      setInput('#newUsername', 'new.person');
      setInput('#newFullName', 'New Person');
      setInput('#newEmail', 'new@ministore.local');
      setInput('#newPassword', 'a-long-enough-password');

      buttonLabelled('Create account')!.click();

      const request = http.expectOne({ method: 'POST', url: USERS });
      expect(request.request.body).toEqual({
        username: 'new.person',
        fullName: 'New Person',
        email: 'new@ministore.local',
        password: 'a-long-enough-password',
      });

      request.flush(user({ id: 'new-id', username: 'new.person' }));
      http.expectOne(USERS).flush([]);
      fixture.detectChanges();

      expect(dom.textContent).toContain('must change this password');
    });

    /** The server's own pattern, enforced early so a 400 becomes an inline message. */
    it('refuses a username the server would reject, without a request', async () => {
      await render();

      buttonLabelled('New account')!.click();
      fixture.detectChanges();

      setInput('#newUsername', 'Not Valid');
      setInput('#newFullName', 'X');
      setInput('#newEmail', 'x@ministore.local');
      setInput('#newPassword', 'a-long-enough-password');

      buttonLabelled('Create account')!.click();
      fixture.detectChanges();

      // http.verify() in afterEach confirms nothing was sent.
      expect(dom.textContent).toContain('A username in that format is required.');
    });

    /** Stated on the form because it changes what the admin must do next. */
    it('warns that the initial password is single-use', async () => {
      await render();

      buttonLabelled('New account')!.click();
      fixture.detectChanges();

      expect(dom.textContent).toContain('must change it at their first sign-in');
    });
  });

  describe('editing an account', () => {
    /**
     * UpdateInternalUserRequest is exactly {email, fullName}. Offering a
     * username or password field would send something the server drops.
     */
    it('sends only email and fullName, and shows username read-only', async () => {
      await render();

      buttonLabelled('Edit')!.click();
      fixture.detectChanges();

      expect(dom.querySelector<HTMLInputElement>('#editUsername')!.disabled).toBe(true);
      expect(dom.querySelector('#editPassword')).toBeNull();

      setInput('#editFullName', 'An Truong Updated');
      buttonLabelled('Save changes')!.click();

      const request = http.expectOne({ method: 'PUT', url: `${USERS}/${user().id}` });
      expect(request.request.body).toEqual({
        email: 'an@ministore.local',
        fullName: 'An Truong Updated',
      });

      request.flush(user({ fullName: 'An Truong Updated' }));
      http.expectOne(USERS).flush([user({ fullName: 'An Truong Updated' })]);
      http.expectOne(`${USERS}/${user().id}/roles`).flush([]);
    });
  });

  describe('status', () => {
    it('suspends an active account', async () => {
      await render();

      buttonLabelled('Suspend')!.click();

      const request = http.expectOne({ method: 'PUT', url: `${USERS}/${user().id}/status` });
      expect(request.request.body).toEqual({ status: 'SUSPENDED' });

      request.flush(user({ status: 'SUSPENDED' }));
      http.expectOne(USERS).flush([user({ status: 'SUSPENDED' })]);
      http.expectOne(`${USERS}/${user().id}/roles`).flush([]);
    });

    it('activates a suspended account', async () => {
      await render({ users: [user({ status: 'SUSPENDED' })] });

      buttonLabelled('Activate')!.click();

      const request = http.expectOne({ method: 'PUT', url: `${USERS}/${user().id}/status` });
      expect(request.request.body).toEqual({ status: 'ACTIVE' });

      request.flush(user());
      http.expectOne(USERS).flush([user()]);
      http.expectOne(`${USERS}/${user().id}/roles`).flush([]);
    });

    /**
     * THE ENUM HAS THREE VALUES AND THE UI OFFERS TWO. Nothing distinguishes
     * SUSPENDED from DISABLED today and login refuses both identically, so a
     * DISABLED row is displayed and left alone rather than reinterpreted.
     */
    it('offers no action on a DISABLED account', async () => {
      await render({ users: [user({ status: 'DISABLED' })] });

      expect(dom.querySelector('.badge-secondary')?.textContent?.trim()).toBe('DISABLED');
      expect(buttonLabelled('Activate')).toBeUndefined();
      expect(buttonLabelled('Suspend')).toBeUndefined();
    });

    /**
     * Nothing server-side prevents this, and the result is losing the
     * dashboard mid-session with no way back unless someone else holds
     * user:update — which, on a system whose only seeded admin is the
     * bootstrap account, can mean nobody.
     */
    it('will not let an administrator suspend their own account', async () => {
      sessionStorage.clear();
      TestBed.configureTestingModule({
        providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
      });
      http = TestBed.inject(HttpTestingController);

      TestBed.inject(SessionStore).write({
        accessToken: ADMIN_TOKEN,
        refreshToken: 'r',
        expiresAt: Date.now() + 900_000,
        mustChangePassword: false,
      });
      // restore() gives AuthService the username this test turns on, and also
      // the token's perms — which do NOT include user:update, because
      // ADMIN_TOKEN carries the four nav-relevant reads and nothing else. So
      // the Suspend button needs granting separately, or the directive hides
      // the very button this test is about.
      TestBed.inject(AuthService).restore();
      TestBed.inject(PermissionService).grant(['user:read', 'user:update']);

      fixture = TestBed.createComponent(UsersPage);
      fixture.detectChanges();

      const self = user({ username: 'admin' });
      http.expectOne(USERS).flush([self]);
      http.expectOne(ROLES).flush(ROLE_LIST);
      http.expectOne(`${USERS}/${self.id}/roles`).flush([]);
      fixture.detectChanges();
      dom = fixture.nativeElement as HTMLElement;

      expect(buttonLabelled('Suspend')!.disabled).toBe(true);
    });
  });

  describe('role assignment', () => {
    /**
     * PUT /{id}/roles is a FULL REPLACE. Submitting only the newly ticked role
     * would silently revoke the rest, which is the defect this asserts
     * against: the body must carry every role the account should end up with.
     */
    it('submits the complete role set, not just the change', async () => {
      await render();

      buttonLabelled('Roles')!.click();
      // The panel re-reads the current roles rather than trusting the list.
      http.expectOne(`${USERS}/${user().id}/roles`).flush([ROLE_LIST[1]]);
      fixture.detectChanges();

      // CATALOG_MANAGER is already held; tick ADMIN as well.
      dom.querySelector<HTMLInputElement>('#role-r-admin')!.click();
      fixture.detectChanges();

      buttonLabelled('Save roles')!.click();

      const request = http.expectOne({ method: 'PUT', url: `${USERS}/${user().id}/roles` });
      expect((request.request.body as { roleIds: string[] }).roleIds.sort()).toEqual([
        'r-admin',
        'r-catalog',
      ]);

      request.flush(ROLE_LIST);
    });

    it('unticking removes a role from the submitted set', async () => {
      await render();

      buttonLabelled('Roles')!.click();
      http.expectOne(`${USERS}/${user().id}/roles`).flush([ROLE_LIST[1]]);
      fixture.detectChanges();

      dom.querySelector<HTMLInputElement>('#role-r-catalog')!.click();
      fixture.detectChanges();

      buttonLabelled('Save roles')!.click();

      const request = http.expectOne({ method: 'PUT', url: `${USERS}/${user().id}/roles` });
      expect((request.request.body as { roleIds: string[] }).roleIds).toEqual([]);

      request.flush([]);
    });
  });

  describe('failures', () => {
    it('reports a refused action without blanking the page', async () => {
      await render();

      buttonLabelled('Suspend')!.click();

      http
        .expectOne({ method: 'PUT', url: `${USERS}/${user().id}/status` })
        .flush({ message: 'Nope.' }, { status: 403, statusText: 'Forbidden' });
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent).toContain('Nope.');
      expect(dom.textContent).toContain('an.truong');
    });

    it('explains a failed listing', async () => {
      sessionStorage.clear();
      TestBed.configureTestingModule({
        providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
      });
      http = TestBed.inject(HttpTestingController);
      TestBed.inject(PermissionService).grant(['user:read']);

      fixture = TestBed.createComponent(UsersPage);
      fixture.detectChanges();

      http.expectOne(USERS).flush(null, { status: 500, statusText: 'Server Error' });
      http.expectOne(ROLES).flush([]);
      fixture.detectChanges();
      dom = fixture.nativeElement as HTMLElement;

      expect(dom.querySelector('.alert-danger')).toBeTruthy();
    });
  });
});
