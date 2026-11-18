import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { CategoryNode } from '../core/catalog.service';
import { CategoryAction, CategoryTree } from './category-tree';

function node(name: string, children: CategoryNode[] = [], active = true): CategoryNode {
  return {
    id: `id-${name}`,
    name,
    slug: name.toLowerCase().replace(/ /g, '-'),
    description: null,
    displayOrder: 0,
    active,
    children,
  };
}

@Component({
  imports: [CategoryTree],
  template: `
    <app-category-tree
      [nodes]="nodes()"
      [editable]="editable()"
      (action)="actions.push($event)"
    />
  `,
})
class Host {
  readonly nodes = signal<readonly CategoryNode[]>([]);
  readonly editable = signal(true);
  readonly actions: CategoryAction[] = [];
}

/**
 * The recursive category tree — TASK-142.
 *
 * THE DEPTH TESTS ARE THE POINT. A component that renders only its top level
 * looks entirely correct against a one-level fixture, and the catalogue is
 * three deep — so every structural test here uses nested data, and one asserts
 * a grandchild by name.
 */
describe('CategoryTree', () => {
  let host: Host;
  let fixture: ReturnType<typeof TestBed.createComponent<Host>>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [Host] }).compileComponents();
    fixture = TestBed.createComponent(Host);
    host = fixture.componentInstance;
  });

  function render() {
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  /**
   * Renders first, then reads.
   *
   * The first version read the DOM without calling detectChanges, so it
   * returned an empty array for every test that did not happen to call
   * render() beforehand — three failures that looked like the component
   * rendering nothing when it had simply never been asked to.
   */
  function names(): string[] {
    fixture.detectChanges();

    return Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('strong')).map(
      (element) => element.textContent?.trim() ?? '',
    );
  }

  it('renders a top-level category', () => {
    host.nodes.set([node('Fresh Food')]);

    expect(names()).toEqual(['Fresh Food']);
  });

  /** THE RECURSION. A grandchild proves it goes deeper than one level. */
  it('renders children and grandchildren', () => {
    host.nodes.set([node('Fresh Food', [node('Vegetables', [node('Leafy greens')])])]);

    expect(names()).toEqual(['Fresh Food', 'Vegetables', 'Leafy greens']);
  });

  it('indents each level below the root', () => {
    host.nodes.set([node('Fresh Food', [node('Vegetables')])]);

    const lists = render().querySelectorAll('ul');
    // The outer list is not indented; the nested one is.
    expect(lists[0].classList.contains('ml-4')).toBe(false);
    expect(lists[1].classList.contains('ml-4')).toBe(true);
  });

  /**
   * v5.5 records that an inactive category is hidden from the storefront tree
   * while remaining in the admin one. Without the badge the two views
   * disagree for no visible reason.
   */
  it('marks an inactive category', () => {
    host.nodes.set([node('Seasonal', [], false)]);

    expect(render().querySelector('.badge-secondary')?.textContent?.trim()).toBe('inactive');
  });

  it('does not mark an active one', () => {
    host.nodes.set([node('Fresh Food')]);

    expect(render().querySelector('.badge-secondary')).toBeNull();
  });

  it('says how many children a node has', () => {
    host.nodes.set([node('Fresh Food', [node('Vegetables'), node('Fruit')])]);

    expect(render().textContent).toContain('2 children');
  });

  it('uses the singular for one child', () => {
    host.nodes.set([node('Fresh Food', [node('Vegetables')])]);

    expect(render().textContent).toContain('1 child');
    expect(render().textContent).not.toContain('1 children');
  });

  it('explains an empty tree', () => {
    host.nodes.set([]);

    expect(render().textContent).toContain('No categories yet.');
  });

  describe('actions', () => {
    beforeEach(() => {
      host.nodes.set([node('Fresh Food', [node('Vegetables')])]);
      render();
    });

    function clickIn(nodeName: string, label: string): void {
      const row = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('li'),
      ).find((li) => li.querySelector('strong')?.textContent?.trim() === nodeName)!;

      const button =
        label === 'add'
          ? row.querySelector<HTMLButtonElement>('button[title="Add a child category"]')
          : Array.from(row.querySelectorAll<HTMLButtonElement>('button')).find(
              (candidate) => candidate.textContent?.trim() === label,
            );

      button!.click();
      fixture.detectChanges();
    }

    it('raises add-child with the node that was clicked', () => {
      clickIn('Fresh Food', 'add');

      expect(host.actions).toEqual([
        { kind: 'add-child', node: expect.objectContaining({ name: 'Fresh Food' }) },
      ]);
    });

    it('raises edit and delete', () => {
      clickIn('Fresh Food', 'Edit');
      clickIn('Fresh Food', 'Delete');

      expect(host.actions.map((action) => action.kind)).toEqual(['edit', 'delete']);
    });

    /**
     * A CHILD'S ACTION MUST REACH THE PAGE. The component forwards its
     * children's output through its own, so without the forwarding binding a
     * nested node's buttons would render, click, and do nothing — the inert
     * shape this project keeps meeting.
     */
    it('forwards a child node’s action up through the root', () => {
      clickIn('Vegetables', 'Edit');

      expect(host.actions).toEqual([
        { kind: 'edit', node: expect.objectContaining({ name: 'Vegetables' }) },
      ]);
    });

    it('forwards a child’s add-child too', () => {
      clickIn('Vegetables', 'add');

      expect(host.actions[0].kind).toBe('add-child');
      expect(host.actions[0].node.name).toBe('Vegetables');
    });
  });

  /** A read-only caller gets the shape and no controls. */
  it('hides every control when not editable', () => {
    host.nodes.set([node('Fresh Food', [node('Vegetables')])]);
    host.editable.set(false);

    expect(render().querySelectorAll('button').length).toBe(0);
    expect(names()).toEqual(['Fresh Food', 'Vegetables']);
  });
});
