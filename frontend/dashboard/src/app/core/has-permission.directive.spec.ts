import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { HasPermission } from './has-permission.directive';
import { PermissionService } from './permission.service';

@Component({
  imports: [HasPermission],
  template: `
    <button id="create" *appHasPermission="'product:create'">New product</button>
    <button id="delete" *appHasPermission="'product:delete'">Delete</button>
    <span id="always">Always here</span>
  `,
})
class Host {}

/**
 * That an element the user may not use disappears — TASK-139's expected
 * result, second half, for the ad-hoc controls the sidenav cannot cover.
 *
 * ASSERTING ABSENCE IS THE WHOLE POINT, and a test that only checked presence
 * would pass against a directive that rendered everything unconditionally.
 * Every case below names what must NOT be in the DOM alongside what must.
 */
describe('HasPermission', () => {
  let permissions: PermissionService;

  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [Host] }).compileComponents();
    permissions = TestBed.inject(PermissionService);
  });

  function render() {
    const fixture = TestBed.createComponent(Host);
    fixture.detectChanges();
    return { fixture, dom: fixture.nativeElement as HTMLElement };
  }

  it('renders an element whose permission the user holds', () => {
    permissions.grant(['product:create']);

    const { dom } = render();

    expect(dom.querySelector('#create')).toBeTruthy();
  });

  /** THE ASSERTION THIS DIRECTIVE EXISTS FOR. */
  it('removes an element whose permission the user lacks', () => {
    permissions.grant(['product:create']);

    const { dom } = render();

    expect(dom.querySelector('#delete')).toBeNull();
  });

  it('removes everything when no permissions are held', () => {
    permissions.revoke();

    const { dom } = render();

    expect(dom.querySelector('#create')).toBeNull();
    expect(dom.querySelector('#delete')).toBeNull();
    // The unguarded sibling proves the template rendered at all, so the two
    // nulls above are the directive working rather than nothing happening.
    expect(dom.querySelector('#always')).toBeTruthy();
  });

  /**
   * THE REASON THIS IS AN EFFECT AND NOT A ONE-TIME CHECK. Permissions arrive
   * after first render — provideSessionRestore grants them during app init,
   * and a sign-in grants them while a page is already on screen. A directive
   * that read them once in its constructor would hide the control forever,
   * with nothing thrown.
   */
  it('reveals an element when its permission arrives after the first render', () => {
    permissions.revoke();

    const { fixture, dom } = render();
    expect(dom.querySelector('#create')).toBeNull();

    permissions.grant(['product:create']);
    fixture.detectChanges();

    expect(dom.querySelector('#create')).toBeTruthy();
  });

  /** And the reverse, which is what sign-out does. */
  it('hides an element again when permissions are revoked', () => {
    permissions.grant(['product:create', 'product:delete']);

    const { fixture, dom } = render();
    expect(dom.querySelector('#create')).toBeTruthy();

    permissions.revoke();
    fixture.detectChanges();

    expect(dom.querySelector('#create')).toBeNull();
    expect(dom.querySelector('#delete')).toBeNull();
  });

  /** Exact match, no implication — the same rule PermissionService keeps. */
  it('does not treat a read permission as implying create', () => {
    permissions.grant(['product:read']);

    const { dom } = render();

    expect(dom.querySelector('#create')).toBeNull();
    expect(dom.querySelector('#delete')).toBeNull();
  });

  /**
   * An unchanged answer must not rebuild the view.
   *
   * Without the `rendered` check the effect would clear and re-create the
   * embedded view on every unrelated permission change, which resets any
   * component state inside it — a half-typed form field vanishing because
   * something elsewhere granted a permission.
   */
  it('keeps the same element instance when an unrelated permission changes', () => {
    permissions.grant(['product:create']);

    const { fixture, dom } = render();
    const before = dom.querySelector('#create');

    permissions.grant(['product:create', 'inventory:read']);
    fixture.detectChanges();

    expect(dom.querySelector('#create')).toBe(before);
  });
});
