import {
  Directive,
  TemplateRef,
  ViewContainerRef,
  effect,
  inject,
  input,
} from '@angular/core';
import { PermissionService } from './permission.service';

/**
 * Hides an element the user lacks permission for — TASK-139.
 *
 *     <button *appHasPermission="'product:create'">New product</button>
 *     <th *appHasPermission="'inventory:update'">Adjust</th>
 *
 * THE SIDENAV DOES NOT USE THIS, AND THAT IS STRUCTURAL RATHER THAN AN
 * OVERSIGHT. It hides items too, but it also drops a section heading whose
 * every item is hidden — and a per-element directive cannot know that all of
 * its siblings vanished. Putting this on each nav link would leave "Commerce"
 * standing above nothing, which TASK-137 has a test against. The sidenav keeps
 * its computed(); this serves the ad-hoc elements TASK-140 onwards will need,
 * where there is no surrounding group to reason about.
 *
 * AN EFFECT RATHER THAN A ONE-TIME CHECK, for the reason TASK-137 found with
 * the sidenav: permissions arrive AFTER the first render. TASK-138's
 * provideSessionRestore grants them during application init, and a sign-in
 * grants them while a page is already on screen. A directive that read
 * permissions once in its constructor would evaluate to "no" and stay there,
 * hiding the control forever with nothing thrown and nothing to see in a
 * stack trace.
 *
 * NOT A SECURITY BOUNDARY — the same restatement as permission.guard.ts, and
 * it matters more here, because this one is the most tempting to misuse.
 * Wrapping a form field in this does not stop the field's value being
 * submitted; wrapping a button does not stop the request it would have made.
 * Anyone can delete a class="ng-star-inserted" node's absence from the DOM by
 * re-granting themselves the permission in a console. Every endpoint behind
 * every one of these controls checks its own permission server-side, and that
 * check is what protects anything.
 */
@Directive({
  selector: '[appHasPermission]',
})
export class HasPermission {
  private readonly templateRef = inject(TemplateRef<unknown>);
  private readonly viewContainer = inject(ViewContainerRef);
  private readonly permissions = inject(PermissionService);

  /** The `resource:action` string the user must hold. */
  readonly appHasPermission = input.required<string>();

  /** Rendered state, tracked so an unchanged answer does not rebuild the view. */
  private rendered = false;

  constructor() {
    effect(() => {
      // Read both signals unconditionally so the effect depends on the
      // permission set as well as the input. Short-circuiting on the input
      // would register no dependency on the permissions and the directive
      // would never re-evaluate when they arrive.
      const required = this.appHasPermission();
      const granted = this.permissions.has(required);

      if (granted === this.rendered) {
        return;
      }

      if (granted) {
        this.viewContainer.createEmbeddedView(this.templateRef);
      } else {
        this.viewContainer.clear();
      }

      this.rendered = granted;
    });
  }
}
