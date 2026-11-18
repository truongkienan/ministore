import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_BASE_URL } from '../core/api.config';
import { CategoryNode } from '../core/catalog.service';
import { PermissionService } from '../core/permission.service';
import { CategoriesPage, slugify } from './categories-page';

const CATEGORIES = `${API_BASE_URL}/api/v1/admin/categories`;

function node(name: string, id: string, children: CategoryNode[] = []): CategoryNode {
  return {
    id,
    name,
    slug: name.toLowerCase().replace(/ /g, '-'),
    description: null,
    displayOrder: 0,
    active: true,
    children,
  };
}

const TREE: CategoryNode[] = [
  node('Fresh Food', 'c-fresh', [node('Vegetables', 'c-veg', [node('Leafy greens', 'c-leafy')])]),
];

describe('CategoriesPage', () => {
  let fixture: ComponentFixture<CategoriesPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;

  async function render(options: { permissions?: string[]; tree?: CategoryNode[] } = {}) {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });

    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(
      options.permissions ?? ['category:read', 'category:create', 'category:update', 'category:delete'],
    );

    fixture = TestBed.createComponent(CategoriesPage);
    fixture.detectChanges();

    http.expectOne(CATEGORIES).flush(options.tree ?? TREE);
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  }

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  function buttonLabelled(label: string): HTMLButtonElement | undefined {
    return Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find(
      (candidate) => candidate.textContent?.trim().startsWith(label),
    );
  }

  function rowFor(name: string): HTMLElement {
    return Array.from(dom.querySelectorAll<HTMLElement>('li')).find(
      (li) => li.querySelector('strong')?.textContent?.trim() === name,
    )!;
  }

  function clickIn(nodeName: string, label: string): void {
    const row = rowFor(nodeName);
    const button =
      label === 'add'
        ? row.querySelector<HTMLButtonElement>('button[title="Add a child category"]')
        : Array.from(row.querySelectorAll<HTMLButtonElement>('button')).find(
            (candidate) => candidate.textContent?.trim() === label,
          );
    button!.click();
    fixture.detectChanges();
  }

  function setInput(selector: string, value: string): void {
    const input = dom.querySelector<HTMLInputElement>(selector)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  it('renders the tree it was given', async () => {
    await render();

    expect(dom.textContent).toContain('Fresh Food');
    expect(dom.textContent).toContain('Leafy greens');
  });

  it('hides every control from a read-only account', async () => {
    await render({ permissions: ['category:read'] });

    expect(dom.textContent).toContain('Fresh Food');
    expect(buttonLabelled('New top-level category')).toBeUndefined();
  });

  describe('creating', () => {
    /**
     * ADD-CHILD IS WHERE THE PARENT IS OBVIOUS, which is the reason the tree
     * exists rather than a flat list with a dropdown.
     */
    it('preselects the clicked node as the parent', async () => {
      await render();

      clickIn('Vegetables', 'add');

      // The panel is the SECOND card: the first is the tree itself, whose
      // header reads "Category tree". The first version of this assertion
      // queried .card-header and matched that one.
      const headers = Array.from(dom.querySelectorAll('.card-header')).map(
        (header) => header.textContent ?? '',
      );
      expect(headers[1]).toContain('New category under');
      expect(dom.querySelector<HTMLSelectElement>('#categoryParent')!.value).toBe('c-veg');
    });

    it('posts the form with the parent id', async () => {
      await render();

      clickIn('Vegetables', 'add');
      setInput('#categoryName', 'Leafy greens');
      buttonLabelled('Save category')!.click();

      const request = http.expectOne({ method: 'POST', url: CATEGORIES });
      expect(request.request.body).toEqual({
        name: 'Leafy greens',
        slug: 'leafy-greens',
        description: '',
        displayOrder: 0,
        active: true,
        parentId: 'c-veg',
      });

      request.flush({ id: 'c-new', name: 'Leafy greens' });
      http.expectOne(CATEGORIES).flush(TREE);
    });

    it('creates at the top level with a null parent', async () => {
      await render();

      buttonLabelled('New top-level category')!.click();
      fixture.detectChanges();
      setInput('#categoryName', 'Pantry');
      buttonLabelled('Save category')!.click();

      const request = http.expectOne({ method: 'POST', url: CATEGORIES });
      expect((request.request.body as { parentId: string | null }).parentId).toBeNull();

      request.flush({ id: 'c-pantry' });
      http.expectOne(CATEGORIES).flush(TREE);
    });

    /** Typing a name fills the slug, so nobody hand-types a URL fragment. */
    it('derives the slug from the name while creating', async () => {
      await render();

      buttonLabelled('New top-level category')!.click();
      fixture.detectChanges();
      setInput('#categoryName', 'Fresh Herbs');

      expect(dom.querySelector<HTMLInputElement>('#categorySlug')!.value).toBe('fresh-herbs');
    });

    /** An edited slug is never overwritten by a later name change. */
    it('stops deriving once the slug is edited by hand', async () => {
      await render();

      buttonLabelled('New top-level category')!.click();
      fixture.detectChanges();
      setInput('#categorySlug', 'my-own-slug');
      setInput('#categoryName', 'Something Else');

      expect(dom.querySelector<HTMLInputElement>('#categorySlug')!.value).toBe('my-own-slug');
    });

    it('refuses an invalid slug without a request', async () => {
      await render();

      buttonLabelled('New top-level category')!.click();
      fixture.detectChanges();
      setInput('#categoryName', 'Valid');
      setInput('#categorySlug', 'Not A Slug');
      buttonLabelled('Save category')!.click();
      fixture.detectChanges();

      // http.verify() in afterEach confirms nothing was sent.
      expect(dom.textContent).toContain('A slug in that format is required.');
    });
  });

  describe('editing', () => {
    /**
     * THE BUG THIS TEST EXISTS FOR. CategoryTreeNode carries no parentId — the
     * tree nests instead — so the current parent has to be found by walking
     * the tree. Reading it off the node would give undefined, and saving would
     * silently re-parent a child to the root.
     */
    it('finds the existing parent by walking the tree', async () => {
      await render();

      clickIn('Vegetables', 'Edit');

      expect(dom.querySelector<HTMLSelectElement>('#categoryParent')!.value).toBe('c-fresh');
    });

    it('keeps a top-level category at the top level', async () => {
      await render();

      clickIn('Fresh Food', 'Edit');

      expect(dom.querySelector<HTMLSelectElement>('#categoryParent')!.value).toBe('');
    });

    it('puts the existing values in the form', async () => {
      await render();

      clickIn('Vegetables', 'Edit');

      expect(dom.querySelector<HTMLInputElement>('#categoryName')!.value).toBe('Vegetables');
      expect(dom.querySelector<HTMLInputElement>('#categorySlug')!.value).toBe('vegetables');
    });

    /** Changing a slug breaks the storefront URL, so a rename must not touch it. */
    it('does not re-derive the slug when the name is edited', async () => {
      await render();

      clickIn('Vegetables', 'Edit');
      setInput('#categoryName', 'Green Vegetables');

      expect(dom.querySelector<HTMLInputElement>('#categorySlug')!.value).toBe('vegetables');
    });

    it('puts the update, not a post', async () => {
      await render();

      clickIn('Vegetables', 'Edit');
      setInput('#categoryName', 'Green Vegetables');
      buttonLabelled('Save category')!.click();

      const request = http.expectOne({ method: 'PUT', url: `${CATEGORIES}/c-veg` });
      expect(request.request.body).toEqual({
        name: 'Green Vegetables',
        slug: 'vegetables',
        description: '',
        displayOrder: 0,
        active: true,
        parentId: 'c-fresh',
      });

      request.flush({ id: 'c-veg' });
      http.expectOne(CATEGORIES).flush(TREE);
    });

    /** A category cannot be its own parent; the obvious case is removed. */
    it('omits the edited category from its own parent list', async () => {
      await render();

      clickIn('Vegetables', 'Edit');

      const values = Array.from(
        dom.querySelectorAll<HTMLOptionElement>('#categoryParent option'),
      ).map((option) => option.value);

      expect(values).not.toContain('c-veg');
      expect(values).toContain('c-fresh');
    });
  });

  describe('deleting', () => {
    it('surfaces the server’s refusal verbatim', async () => {
      await render();

      clickIn('Fresh Food', 'Delete');

      http.expectOne({ method: 'DELETE', url: `${CATEGORIES}/c-fresh` }).flush(
        { code: 'CATEGORY_HAS_CHILDREN', message: 'Remove its 1 child category first.' },
        { status: 409, statusText: 'Conflict' },
      );
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent).toContain(
        'Remove its 1 child category first.',
      );
    });

    it('reloads after a successful delete', async () => {
      await render();

      clickIn('Leafy greens', 'Delete');
      http
        .expectOne({ method: 'DELETE', url: `${CATEGORIES}/c-leafy` })
        .flush(null, { status: 204, statusText: 'No Content' });
      http.expectOne(CATEGORIES).flush([node('Fresh Food', 'c-fresh')]);
      fixture.detectChanges();

      expect(dom.textContent).toContain('Deleted Leafy greens');
    });
  });
});

/**
 * The slug derivation, tested separately because it has to survive Vietnamese.
 *
 * The catalogue is a Vietnamese grocery, so stripping diacritics rather than
 * dropping the characters is what keeps "Rau Mùi" a readable slug instead of
 * "rau-m".
 */
describe('slugify', () => {
  it('lowercases and hyphenates', () => {
    expect(slugify('Fresh Herbs')).toBe('fresh-herbs');
  });

  it('strips Vietnamese diacritics rather than the letters', () => {
    expect(slugify('Rau Mùi')).toBe('rau-mui');
    expect(slugify('Cà rốt')).toBe('ca-rot');
    expect(slugify('Đậu phụ')).toBe('dau-phu');
  });

  it('collapses runs of punctuation into one hyphen', () => {
    expect(slugify('Fruit & Veg -- fresh!')).toBe('fruit-veg-fresh');
  });

  it('trims leading and trailing hyphens', () => {
    expect(slugify('  Spaced  ')).toBe('spaced');
    expect(slugify('!!!Bang!!!')).toBe('bang');
  });

  /** Everything it produces must satisfy the server's pattern. */
  it('always produces something the server accepts', () => {
    const pattern = /^[a-z0-9]+(-[a-z0-9]+)*$/;

    for (const input of ['Fresh Food', 'Rau Mùi', 'Đậu phụ', 'Fruit & Veg', '  Spaced  ', 'A1']) {
      expect(slugify(input), `slugify(${input})`).toMatch(pattern);
    }
  });
});
