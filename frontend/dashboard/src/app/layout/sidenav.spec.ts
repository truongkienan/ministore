import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { PermissionService } from '../core/permission.service';
import { Sidenav } from './sidenav';

/**
 * That navigation renders from configuration and hides what the user may not
 * use — TASK-137, and this is the expected result stated almost verbatim.
 *
 * EVERY TEST GRANTS ITS OWN PERMISSIONS and asserts what is ABSENT as well as
 * what is present. Asserting only presence is the trap here: a sidenav that
 * ignored permissions entirely and rendered all five items would pass every
 * "is Orders shown?" check ever written. The filtering only shows up in what
 * is missing.
 */
describe('Sidenav', () => {
  let permissions: PermissionService;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [Sidenav],
      providers: [provideRouter([])],
    }).compileComponents();

    permissions = TestBed.inject(PermissionService);
  });

  /** Rendered link labels, in order. */
  async function renderedLabels(): Promise<string[]> {
    const fixture = TestBed.createComponent(Sidenav);
    await fixture.whenStable();
    fixture.detectChanges();

    return Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.sb-sidenav-menu .nav-link'),
    ).map((a) => a.textContent?.trim() ?? '');
  }

  async function renderedHeadings(): Promise<string[]> {
    const fixture = TestBed.createComponent(Sidenav);
    await fixture.whenStable();
    fixture.detectChanges();

    return Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.sb-sidenav-menu-heading'),
    ).map((d) => d.textContent?.trim() ?? '');
  }

  it('renders every item when the user holds every permission', async () => {
    permissions.grant([
      'order:read',
      'product:read',
      'inventory:read',
      'customer:read',
    ]);

    expect(await renderedLabels()).toEqual([
      'Dashboard',
      'Orders',
      'Products',
      'Inventory',
      'Customers',
    ]);
  });

  /**
   * THE TEST THIS TASK EXISTS FOR. A catalog manager holds product and
   * inventory reads but not order or customer, so three of the five items must
   * not render — including Dashboard, which requires order:read.
   */
  it('hides items whose permission the user does not hold', async () => {
    permissions.grant(['product:read', 'inventory:read']);

    const labels = await renderedLabels();

    expect(labels).toEqual(['Products', 'Inventory']);
    expect(labels).not.toContain('Orders');
    expect(labels).not.toContain('Customers');
    expect(labels).not.toContain('Dashboard');
  });

  /**
   * A heading with nothing under it tells the user something is missing
   * without telling them what, which is worse than omitting it.
   */
  it('drops a section whose every item is hidden', async () => {
    // customer:read, NOT order:read. The first version of this test granted
    // order:read and expected only Core — but Orders requires order:read too,
    // so Commerce rendered as well and the assertion was wrong about the
    // configuration it was testing. customer:read belongs to exactly one item,
    // which is what makes the dropped section observable.
    permissions.grant(['customer:read']);

    expect(await renderedHeadings()).toEqual(['Commerce']);
    expect(await renderedLabels()).toEqual(['Customers']);
  });

  /** Signed out, or signed in with nothing: no navigation at all. */
  it('renders nothing when no permissions are held', async () => {
    permissions.revoke();

    expect(await renderedLabels()).toEqual([]);
    expect(await renderedHeadings()).toEqual([]);
  });

  /**
   * EXACT MATCH, no implication. The server lists product:read and
   * product:update separately and a role may hold either, so inferring one
   * from the other here would show an item the server then refuses.
   */
  it('does not treat a write permission as implying read', async () => {
    permissions.grant(['product:update', 'product:create', 'product:delete']);

    expect(await renderedLabels()).toEqual([]);
  });

  /**
   * The filtering must react to permissions arriving AFTER first render,
   * because that is what sign-in does: TASK-138 grants them once the shell is
   * already on screen. A plain array would leave the nav empty until something
   * else happened to trigger change detection.
   */
  it('re-filters when permissions arrive after the first render', async () => {
    permissions.revoke();

    const fixture = TestBed.createComponent(Sidenav);
    await fixture.whenStable();
    fixture.detectChanges();

    const dom = fixture.nativeElement as HTMLElement;
    expect(dom.querySelectorAll('.sb-sidenav-menu .nav-link').length).toBe(0);

    // Two, not one: order:read gates both Dashboard and Orders. The count is
    // the point — it has to change from zero, not be a specific number for its
    // own sake.
    permissions.grant(['order:read']);
    fixture.detectChanges();

    expect(dom.querySelectorAll('.sb-sidenav-menu .nav-link').length).toBe(2);
  });

  /** Every rendered link keeps the icon the sidenav's grid positions. */
  it('gives every rendered link an icon', async () => {
    permissions.grant(['order:read', 'product:read']);

    const fixture = TestBed.createComponent(Sidenav);
    await fixture.whenStable();
    fixture.detectChanges();

    const links = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.sb-sidenav-menu .nav-link'),
    );
    expect(links.length).toBeGreaterThan(0);

    for (const link of links) {
      expect(link.querySelector('.sb-nav-link-icon i.fas')).toBeTruthy();
    }
  });
});
