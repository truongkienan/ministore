import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_BASE_URL } from '../core/api.config';
import { Role } from '../core/internal-users.service';
import { PermissionService } from '../core/permission.service';
import { Permission } from '../core/roles.service';
import { RolesPage } from './roles-page';

const ROLES = `${API_BASE_URL}/api/v1/internal/roles`;
const PERMISSIONS = `${API_BASE_URL}/api/v1/internal/permissions`;

const ADMIN_ROLE: Role = {
  id: 'r-admin',
  name: 'ADMIN',
  description: 'Full access to every dashboard function',
  system: true,
};

const CUSTOM_ROLE: Role = {
  id: 'r-custom',
  name: 'SUPPORT_LEAD',
  description: 'Handles escalations',
  system: false,
};

const CATALOGUE: Permission[] = [
  { id: 'p-product-read', resource: 'product', action: 'read', code: 'product:read', description: 'View products' },
  { id: 'p-product-create', resource: 'product', action: 'create', code: 'product:create', description: 'Create products' },
  { id: 'p-order-read', resource: 'order', action: 'read', code: 'order:read', description: 'View orders' },
];

/**
 * Role and permission management — TASK-141.
 *
 * THE TWO TESTS THAT MATTER MOST ARE ABOUT WHAT IS *NOT* OFFERED. A system
 * role must expose no edit, permission or delete control, because the API
 * refuses all three and buttons that always 409 are worse than no buttons —
 * and the permission panel must submit the COMPLETE set, because
 * PUT /{id}/permissions replaces rather than merges, so sending the delta
 * silently revokes everything else.
 */
describe('RolesPage', () => {
  let fixture: ComponentFixture<RolesPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;

  async function render(options: { permissions?: string[]; roles?: Role[] } = {}) {
    sessionStorage.clear();

    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });

    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(
      options.permissions ?? ['role:read', 'role:create', 'role:update', 'role:delete'],
    );

    fixture = TestBed.createComponent(RolesPage);
    fixture.detectChanges();

    const roles = options.roles ?? [ADMIN_ROLE, CUSTOM_ROLE];
    http.expectOne(ROLES).flush(roles);
    http.expectOne(PERMISSIONS).flush(CATALOGUE);

    for (const role of roles) {
      http.expectOne(`${ROLES}/${role.id}/permissions`).flush(
        role.system ? CATALOGUE : [CATALOGUE[0]],
      );
    }

    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  }

  afterEach(() => {
    http.verify();
    sessionStorage.clear();
    TestBed.resetTestingModule();
  });

  /** Scoped outside thead, since DataTable renders sort controls as buttons. */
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
    it('shows both kinds of role with their permission counts', async () => {
      await render();

      expect(dom.textContent).toContain('ADMIN');
      expect(dom.textContent).toContain('SUPPORT_LEAD');
      expect(dom.querySelector('.badge-dark')?.textContent?.trim()).toBe('system');
      expect(dom.textContent).toContain('3 permission(s)');
      expect(dom.textContent).toContain('1 permission(s)');
    });

    it('says none rather than zero for a role with no permissions', async () => {
      sessionStorage.clear();
      TestBed.configureTestingModule({
        providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
      });
      http = TestBed.inject(HttpTestingController);
      TestBed.inject(PermissionService).grant(['role:read']);

      fixture = TestBed.createComponent(RolesPage);
      fixture.detectChanges();
      http.expectOne(ROLES).flush([CUSTOM_ROLE]);
      http.expectOne(PERMISSIONS).flush(CATALOGUE);
      http.expectOne(`${ROLES}/${CUSTOM_ROLE.id}/permissions`).flush([]);
      fixture.detectChanges();
      dom = fixture.nativeElement as HTMLElement;

      expect(dom.textContent).toContain('none');
    });
  });

  describe('system roles', () => {
    /**
     * THE FIRST OF THE TWO TESTS THIS PAGE EXISTS FOR. The API refuses a
     * rename, a permission change and a delete on a system role, and an ADMIN
     * holding role:update is refused just the same — so this cannot be done
     * with *appHasPermission and has to be a per-row check.
     */
    it('offers no controls at all, and says why', async () => {
      await render({ roles: [ADMIN_ROLE] });

      expect(buttonLabelled('Edit')).toBeUndefined();
      expect(buttonLabelled('Permissions')).toBeUndefined();
      expect(buttonLabelled('Delete')).toBeUndefined();
      expect(dom.textContent).toContain('read-only — defined by migration');
    });

    /** But they are listed: "what does CATALOG_MANAGER grant?" needs an answer. */
    it('still lists them with their permissions visible', async () => {
      await render({ roles: [ADMIN_ROLE] });

      expect(dom.textContent).toContain('ADMIN');
      expect(dom.querySelector('[title*="product:read"]')).toBeTruthy();
    });

    /** A custom role in the same table keeps all three controls. */
    it('does not suppress controls on a custom role beside them', async () => {
      await render();

      expect(buttonLabelled('Edit')).toBeDefined();
      expect(buttonLabelled('Permissions')).toBeDefined();
      expect(buttonLabelled('Delete')).toBeDefined();
    });
  });

  describe('permissions', () => {
    it('hides every control from an account holding only role:read', async () => {
      await render({ permissions: ['role:read'] });

      expect(dom.textContent).toContain('SUPPORT_LEAD');
      expect(buttonLabelled('New role')).toBeUndefined();
      expect(buttonLabelled('Edit')).toBeUndefined();
      expect(buttonLabelled('Delete')).toBeUndefined();
    });

    it('shows delete only with role:delete', async () => {
      await render({ permissions: ['role:read', 'role:update'] });

      expect(buttonLabelled('Edit')).toBeDefined();
      expect(buttonLabelled('Delete')).toBeUndefined();
    });
  });

  describe('the permission assignment screen', () => {
    /** Twenty-one flat checkboxes is a wall; grouping is the readable form. */
    it('groups the catalogue by resource', async () => {
      await render();

      buttonLabelled('Permissions')!.click();
      http.expectOne(`${ROLES}/${CUSTOM_ROLE.id}/permissions`).flush([CATALOGUE[0]]);
      fixture.detectChanges();

      const headings = Array.from(dom.querySelectorAll('h6')).map((h) => h.textContent?.trim());
      expect(headings).toContain('order');
      expect(headings).toContain('product');
    });

    it('starts with the role’s current permissions ticked', async () => {
      await render();

      buttonLabelled('Permissions')!.click();
      http.expectOne(`${ROLES}/${CUSTOM_ROLE.id}/permissions`).flush([CATALOGUE[0]]);
      fixture.detectChanges();

      expect(dom.querySelector<HTMLInputElement>('#perm-p-product-read')!.checked).toBe(true);
      expect(dom.querySelector<HTMLInputElement>('#perm-p-order-read')!.checked).toBe(false);
    });

    /**
     * THE SECOND TEST THIS PAGE EXISTS FOR. PUT /{id}/permissions REPLACES, so
     * submitting only the newly ticked box would silently strip everything
     * else the role held.
     */
    it('submits the complete set, not the change', async () => {
      await render();

      buttonLabelled('Permissions')!.click();
      http.expectOne(`${ROLES}/${CUSTOM_ROLE.id}/permissions`).flush([CATALOGUE[0]]);
      fixture.detectChanges();

      dom.querySelector<HTMLInputElement>('#perm-p-order-read')!.click();
      fixture.detectChanges();

      buttonLabelled('Save permissions')!.click();

      const request = http.expectOne({ method: 'PUT', url: `${ROLES}/${CUSTOM_ROLE.id}/permissions` });
      expect((request.request.body as { permissionIds: string[] }).permissionIds.sort()).toEqual([
        'p-order-read',
        'p-product-read',
      ]);

      request.flush([CATALOGUE[0], CATALOGUE[2]]);
    });

    it('unticking removes a permission from the submitted set', async () => {
      await render();

      buttonLabelled('Permissions')!.click();
      http.expectOne(`${ROLES}/${CUSTOM_ROLE.id}/permissions`).flush([CATALOGUE[0]]);
      fixture.detectChanges();

      dom.querySelector<HTMLInputElement>('#perm-p-product-read')!.click();
      fixture.detectChanges();

      buttonLabelled('Save permissions')!.click();

      const request = http.expectOne({ method: 'PUT', url: `${ROLES}/${CUSTOM_ROLE.id}/permissions` });
      expect((request.request.body as { permissionIds: string[] }).permissionIds).toEqual([]);
      request.flush([]);
    });

    /**
     * "Immediately" is true by a mechanism the user cannot see — the member's
     * token is reissued on its next refresh, re-reading permissions from the
     * database — so the page says where the change lands.
     */
    it('explains when members pick the change up', async () => {
      await render();

      buttonLabelled('Permissions')!.click();
      http.expectOne(`${ROLES}/${CUSTOM_ROLE.id}/permissions`).flush([CATALOGUE[0]]);
      fixture.detectChanges();

      buttonLabelled('Save permissions')!.click();
      http
        .expectOne({ method: 'PUT', url: `${ROLES}/${CUSTOM_ROLE.id}/permissions` })
        .flush([CATALOGUE[0]]);
      fixture.detectChanges();

      expect(dom.querySelector('.alert-success')?.textContent).toContain('session next refreshes');
    });
  });

  describe('creating a role', () => {
    it('posts the name and description', async () => {
      await render();

      buttonLabelled('New role')!.click();
      fixture.detectChanges();

      setInput('#newRoleName', 'SUPPORT_LEAD_2');
      setInput('#newRoleDescription', 'Second line');
      buttonLabelled('Create role')!.click();

      const request = http.expectOne({ method: 'POST', url: ROLES });
      expect(request.request.body).toEqual({
        name: 'SUPPORT_LEAD_2',
        description: 'Second line',
      });

      request.flush({ ...CUSTOM_ROLE, id: 'r-new', name: 'SUPPORT_LEAD_2' });
      http.expectOne(ROLES).flush([]);
      fixture.detectChanges();

      expect(dom.textContent).toContain('holds no permissions yet');
    });

    /** The server's pattern, enforced early so a 400 becomes an inline message. */
    it('refuses a lowercase name without a request', async () => {
      await render();

      buttonLabelled('New role')!.click();
      fixture.detectChanges();

      setInput('#newRoleName', 'support_lead');
      buttonLabelled('Create role')!.click();
      fixture.detectChanges();

      // http.verify() in afterEach confirms nothing was sent.
      expect(dom.textContent).toContain('A name in that format is required.');
    });
  });

  describe('deleting a role', () => {
    /**
     * Roles CAN be deleted, unlike internal accounts. The server refuses when
     * accounts still hold one, and the count in its message is the useful part
     * — "3 account(s) still hold this role." — so it is shown verbatim.
     */
    it('surfaces ROLE_IN_USE with the server’s count', async () => {
      await render();

      buttonLabelled('Delete')!.click();

      http.expectOne({ method: 'DELETE', url: `${ROLES}/${CUSTOM_ROLE.id}` }).flush(
        { code: 'ROLE_IN_USE', message: '3 account(s) still hold this role.' },
        { status: 409, statusText: 'Conflict' },
      );
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent).toContain(
        '3 account(s) still hold this role.',
      );
    });

    it('reloads after a successful delete', async () => {
      await render();

      buttonLabelled('Delete')!.click();
      http
        .expectOne({ method: 'DELETE', url: `${ROLES}/${CUSTOM_ROLE.id}` })
        .flush(null, { status: 204, statusText: 'No Content' });

      http.expectOne(ROLES).flush([ADMIN_ROLE]);
      http.expectOne(`${ROLES}/${ADMIN_ROLE.id}/permissions`).flush(CATALOGUE);
      fixture.detectChanges();

      expect(dom.textContent).toContain('Deleted SUPPORT_LEAD');
      expect(dom.textContent).not.toContain('SUPPORT_LEAD<');
    });
  });

  /** The page still works when the catalogue request fails. */
  it('degrades to the listing when the catalogue cannot be loaded', async () => {
    sessionStorage.clear();
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(['role:read', 'role:update']);

    fixture = TestBed.createComponent(RolesPage);
    fixture.detectChanges();
    http.expectOne(ROLES).flush([CUSTOM_ROLE]);
    http.expectOne(PERMISSIONS).flush(null, { status: 500, statusText: 'Server Error' });
    http.expectOne(`${ROLES}/${CUSTOM_ROLE.id}/permissions`).flush([]);
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;

    expect(dom.textContent).toContain('SUPPORT_LEAD');

    buttonLabelled('Permissions')!.click();
    http.expectOne(`${ROLES}/${CUSTOM_ROLE.id}/permissions`).flush([]);
    fixture.detectChanges();

    expect(dom.textContent).toContain('catalogue could not be loaded');
  });
});
