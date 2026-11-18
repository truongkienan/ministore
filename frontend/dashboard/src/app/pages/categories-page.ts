import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Breadcrumb } from '../layout/breadcrumb';
import { CatalogService, CategoryNode } from '../core/catalog.service';
import { HasPermission } from '../core/has-permission.directive';
import { CategoryAction, CategoryTree } from '../shared/category-tree';

type Panel =
  | { readonly kind: 'none' }
  | { readonly kind: 'create'; readonly parent: CategoryNode | null }
  | { readonly kind: 'edit'; readonly node: CategoryNode };

/**
 * Category tree management — TASK-142, first half.
 *
 * THE TREE IS THE POINT, not a nicety. v5.5 records that the storefront's
 * category filter rolls up to descendants through a recursive CTE, so a
 * category's position decides which products it shows — and an admin cannot
 * reason about that from a flat list.
 *
 * SLUGS ARE DERIVED FROM THE NAME, with an override. `^[a-z0-9]+(-[a-z0-9]+)*$`
 * is the server's pattern, and asking someone to hand-type a URL slug for
 * every category is how you get "Fresh Food " with a trailing space rejected
 * as a 400 they have to decode. Derivation is a convenience over the rule, not
 * a replacement: the field stays editable and the server still validates.
 *
 * NO MOVE OPERATION, DELIBERATELY. `UpdateCategoryRequest` carries `parentId`,
 * so re-parenting is possible — but it belongs on the edit form rather than as
 * drag-and-drop, which needs pointer handling this page does not justify.
 */
@Component({
  selector: 'app-categories-page',
  imports: [Breadcrumb, CategoryTree, HasPermission, ReactiveFormsModule],
  templateUrl: './categories-page.html',
})
export class CategoriesPage implements OnInit {
  private readonly catalog = inject(CatalogService);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly tree = signal<readonly CategoryNode[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly panel = signal<Panel>({ kind: 'none' });

  protected readonly form = this.formBuilder.nonNullable.group({
    name: ['', [Validators.required, Validators.maxLength(100)]],
    slug: [
      '',
      [Validators.required, Validators.pattern(/^[a-z0-9]+(-[a-z0-9]+)*$/), Validators.maxLength(120)],
    ],
    description: ['', Validators.maxLength(2000)],
    displayOrder: [0, [Validators.required, Validators.min(0)]],
    active: [true],

    /*
     * A FORM CONTROL RATHER THAN A SIGNAL, and the first version was a signal
     * bound with [value] — which does not work on a <select> whose options are
     * rendered by @for in the same change-detection pass. The browser applies
     * the value before the options exist, finds no match, and resets it to the
     * empty string, so editing a child silently showed "(top level)" and
     * saving would have re-parented it to the root.
     *
     * formControlName has none of that problem: Angular's SelectControlValueAccessor
     * tracks the options and applies the value once they are there.
     *
     * A STRING RATHER THAN string | null, with '' meaning top level. [ngValue]
     * would carry a real null, but it writes an opaque index into the DOM's
     * value attribute, which nothing can assert against. The empty string is
     * mapped back to null on submit — one explicit line, in exchange for a
     * select whose value is the category id a test can read.
     */
    parentId: [''],
  });

  /** Flattened, for the edit form's parent selector. */
  protected readonly flat = computed<readonly { id: string; label: string }[]>(() => {
    const out: { id: string; label: string }[] = [];

    const walk = (nodes: readonly CategoryNode[], depth: number): void => {
      for (const node of nodes) {
        out.push({ id: node.id, label: `${'  '.repeat(depth)}${node.name}` });
        walk(node.children, depth + 1);
      }
    };

    walk(this.tree(), 0);
    return out;
  });

  ngOnInit(): void {
    this.reload();
  }

  protected reload(): void {
    this.loading.set(true);
    this.error.set(null);

    this.catalog.categoryTree().subscribe({
      next: (tree) => {
        this.tree.set(tree);
        this.loading.set(false);
      },
      error: (error: unknown) => {
        this.error.set(messageFrom(error));
        this.loading.set(false);
      },
    });
  }

  protected onAction(action: CategoryAction): void {
    switch (action.kind) {
      case 'add-child':
        this.openCreate(action.node);
        return;
      case 'edit':
        this.openEdit(action.node);
        return;
      case 'delete':
        this.remove(action.node);
        return;
    }
  }

  protected openCreate(parent: CategoryNode | null): void {
    this.form.reset({
      name: '',
      slug: '',
      description: '',
      displayOrder: 0,
      active: true,
      parentId: parent?.id ?? '',
    });
    this.notice.set(null);
    this.panel.set({ kind: 'create', parent });
  }

  protected openEdit(node: CategoryNode): void {
    this.form.setValue({
      name: node.name,
      slug: node.slug,
      description: node.description ?? '',
      displayOrder: node.displayOrder,
      active: node.active,
      // The tree node carries no parentId — CategoryTreeNode nests instead —
      // so the current parent is found by walking the tree. Without this,
      // editing a child would silently re-parent it to the root.
      parentId: this.parentOf(node.id) ?? '',
    });
    this.notice.set(null);
    this.panel.set({ kind: 'edit', node });
  }

  protected closePanel(): void {
    this.panel.set({ kind: 'none' });
  }

  /**
   * Derives a slug from the name, unless the slug has been edited by hand.
   *
   * Only while creating: changing an existing category's slug breaks the
   * storefront URL that points at it, so an edit leaves it exactly as typed.
   */
  protected onNameInput(value: string): void {
    if (this.panel().kind !== 'create' || this.form.controls.slug.dirty) {
      return;
    }

    this.form.controls.slug.setValue(slugify(value));
  }

  protected submit(): void {
    const open = this.panel();
    if (open.kind === 'none' || this.form.invalid || this.busy()) {
      this.form.markAllAsTouched();
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    const raw = this.form.getRawValue();

    // '' is how the select says "top level"; the server wants null.
    const input = { ...raw, parentId: raw.parentId === '' ? null : raw.parentId };

    const request =
      open.kind === 'create'
        ? this.catalog.createCategory(input)
        : this.catalog.updateCategory(open.node.id, input);

    request.subscribe({
      next: (saved) => {
        this.busy.set(false);
        this.closePanel();
        this.notice.set(
          open.kind === 'create' ? `Created ${saved.name}.` : `Updated ${saved.name}.`,
        );
        this.reload();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        this.error.set(messageFrom(error));
      },
    });
  }

  private remove(node: CategoryNode): void {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);
    this.error.set(null);

    this.catalog.deleteCategory(node.id).subscribe({
      next: () => {
        this.busy.set(false);
        this.notice.set(`Deleted ${node.name}.`);
        this.reload();
      },
      error: (error: unknown) => {
        this.busy.set(false);
        // A category with children or products is refused server-side; its
        // message explains which, so it is shown verbatim.
        this.error.set(messageFrom(error));
      },
    });
  }

  /** The id of the node whose children contain this one, or null at the root. */
  private parentOf(id: string): string | null {
    const walk = (nodes: readonly CategoryNode[], parent: string | null): string | null => {
      for (const node of nodes) {
        if (node.id === id) {
          return parent;
        }
        const found = walk(node.children, node.id);
        if (found !== null) {
          return found;
        }
      }
      return null;
    };

    return walk(this.tree(), null);
  }
}

/** Name to slug, matching the server's pattern rather than approximating it. */
export function slugify(value: string): string {
  return value
    .toLowerCase()
    .normalize('NFD')
    // Strip combining marks, so "Rau Mùi" becomes "rau-mui" rather than
    // losing the vowel entirely — the catalogue is Vietnamese.
    .replace(/[̀-ͯ]/g, '')
    .replace(/đ/g, 'd')
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');
}

function messageFrom(error: unknown): string {
  const body = (error as { error?: { message?: unknown } } | null)?.error;

  if (body !== undefined && body !== null && typeof body.message === 'string') {
    return body.message;
  }

  const status = (error as { status?: unknown } | null)?.status;

  if (status === 403) {
    return 'Your account does not hold the permission for that.';
  }

  return status === 0
    ? 'Could not reach the server. Check that the API gateway is running.'
    : 'That did not work. Try again.';
}
