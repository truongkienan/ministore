import { Component, input, output } from '@angular/core';
import { CategoryNode } from '../core/catalog.service';

/** What a node button asks the page to do. */
export interface CategoryAction {
  readonly kind: 'add-child' | 'edit' | 'delete';
  readonly node: CategoryNode;
}

/**
 * The category hierarchy, rendered as a tree — TASK-142.
 *
 * RECURSIVE, BY RENDERING ITSELF. `GET /admin/categories` returns
 * CategoryTreeNode with children nested, so the component mirrors the shape
 * the API actually produces rather than flattening it and reconstructing the
 * depth.
 *
 * WHY NOT DataTable: a table cannot show a hierarchy. Flattening with an
 * indent column was the alternative, and it buys sorting — which then has to
 * be disabled, because sorting a flattened tree by name scrambles parents away
 * from their children into a list that means nothing.
 *
 * AND THE HIERARCHY IS NOT DECORATION. v5.5 records that the storefront's
 * category filter ROLLS UP TO DESCENDANTS via a recursive CTE — clicking
 * "Fresh Food" shows products in "Vegetables" — so where a category sits
 * changes what it displays. An admin moving one needs to see the shape they
 * are changing.
 *
 * ONE OUTPUT RATHER THAN THREE, because a recursive component has to forward
 * events from its children as well as raise its own, and three outputs means
 * nine forwarding bindings. A single tagged action keeps that to one.
 */
@Component({
  selector: 'app-category-tree',
  imports: [CategoryTree],
  template: `
    <ul class="list-unstyled mb-0" [class.ml-4]="depth() > 0">
      @for (node of nodes(); track node.id) {
        <li class="py-1 border-bottom">
          <div class="d-flex justify-content-between align-items-center">
            <span>
              <!--
                A marker rather than a collapse toggle: collapsing needs state
                per node, and a catalogue tree two or three deep is more
                readable fully expanded than behind disclosure arrows.
              -->
              @if (node.children.length) {
                <i class="fas fa-folder-open text-muted mr-2"></i>
              } @else {
                <i class="fas fa-tag text-muted mr-2"></i>
              }

              <strong>{{ node.name }}</strong>
              <code class="small text-muted ml-2">{{ node.slug }}</code>

              <!--
                INACTIVE IS SHOWN, because v5.5 records that an inactive
                category is hidden from the storefront tree while remaining in
                the admin one. Without this badge the two views disagree for no
                visible reason.
              -->
              @if (!node.active) {
                <span class="badge badge-secondary ml-2">inactive</span>
              }

              @if (node.children.length) {
                <span class="small text-muted ml-2">
                  {{ node.children.length }} child{{ node.children.length === 1 ? '' : 'ren' }}
                </span>
              }
            </span>

            @if (editable()) {
              <div class="btn-group btn-group-sm">
                <button
                  type="button"
                  class="btn btn-outline-secondary"
                  title="Add a child category"
                  (click)="action.emit({ kind: 'add-child', node })"
                >
                  <i class="fas fa-plus"></i>
                </button>
                <button
                  type="button"
                  class="btn btn-outline-secondary"
                  (click)="action.emit({ kind: 'edit', node })"
                >
                  Edit
                </button>
                <button
                  type="button"
                  class="btn btn-outline-danger"
                  (click)="action.emit({ kind: 'delete', node })"
                >
                  Delete
                </button>
              </div>
            }
          </div>

          @if (node.children.length) {
            <!--
              The recursion. Child actions are forwarded through the same
              output, so the page receives every node's events from one place
              regardless of depth.
            -->
            <app-category-tree
              [nodes]="node.children"
              [depth]="depth() + 1"
              [editable]="editable()"
              (action)="action.emit($event)"
            />
          }
        </li>
      } @empty {
        @if (depth() === 0) {
          <li class="text-muted py-2">No categories yet.</li>
        }
      }
    </ul>
  `,
})
export class CategoryTree {
  readonly nodes = input.required<readonly CategoryNode[]>();

  /** Indents each level; the root renders at zero. */
  readonly depth = input(0);

  /** False hides every control, for a caller that only needs to show the shape. */
  readonly editable = input(true);

  readonly action = output<CategoryAction>();
}
