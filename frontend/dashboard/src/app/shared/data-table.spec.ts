import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ColumnDef, DataTable } from './data-table';

interface Row {
  readonly name: string;
  readonly team: string;
}

@Component({
  imports: [DataTable],
  template: `
    <app-data-table
      [rows]="rows()"
      [columns]="columns"
      [pageSize]="pageSize()"
      [searchable]="searchable()"
      emptyMessage="Nothing here."
    />
  `,
})
class Host {
  readonly rows = signal<readonly Row[]>([]);
  readonly pageSize = signal(25);
  readonly searchable = signal(true);

  readonly columns: readonly ColumnDef<Row>[] = [
    { header: 'Name', value: (row) => row.name },
    { header: 'Team', value: (row) => row.team, sortable: false },
  ];
}

/**
 * The dashboard's shared table — TASK-140.
 *
 * TESTED HARDER THAN ONE PAGE WOULD WARRANT, because four later pages copy it:
 * TASK-142, TASK-143, TASK-144 and TASK-205 are all `tables.html` in TASK-134's
 * mapping. A defect here is a defect in five places, and the sort/page
 * interaction in particular is the kind that looks right on the first page of
 * results.
 */
describe('DataTable', () => {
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

  function bodyRows(): string[][] {
    return Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr')).map(
      (tr) => Array.from(tr.querySelectorAll('td')).map((td) => td.textContent?.trim() ?? ''),
    );
  }

  function firstColumn(): string[] {
    return bodyRows().map((cells) => cells[0]);
  }

  function clickHeader(header: string): void {
    const button = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLButtonElement>('thead button'),
    ).find((candidate) => candidate.textContent?.includes(header));

    button!.click();
    fixture.detectChanges();
  }

  function search(term: string): void {
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      'input[type="search"]',
    )!;
    input.value = term;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  it('renders a row per item and a header per column', () => {
    host.rows.set([
      { name: 'ada', team: 'platform' },
      { name: 'grace', team: 'tooling' },
    ]);

    const dom = render();

    expect(dom.querySelectorAll('thead th').length).toBe(2);
    expect(firstColumn()).toEqual(['ada', 'grace']);
  });

  /**
   * An empty table with no message reads as a page that failed to load, which
   * sends the reader looking for a bug instead of a reason.
   */
  it('explains an empty table rather than rendering nothing', () => {
    host.rows.set([]);

    expect(render().textContent).toContain('Nothing here.');
  });

  it('distinguishes "no data" from "no matches"', () => {
    host.rows.set([{ name: 'ada', team: 'platform' }]);
    render();

    search('zzz');

    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('Nothing matches that search.');
    expect(text).not.toContain('Nothing here.');
  });

  describe('sorting', () => {
    beforeEach(() => {
      host.rows.set([
        { name: 'grace', team: 'tooling' },
        { name: 'ada', team: 'platform' },
        { name: 'alan', team: 'theory' },
      ]);
      render();
    });

    it('sorts ascending on the first click and descending on the second', () => {
      clickHeader('Name');
      expect(firstColumn()).toEqual(['ada', 'alan', 'grace']);

      clickHeader('Name');
      expect(firstColumn()).toEqual(['grace', 'alan', 'ada']);
    });

    /** A column marked sortable:false renders no button to click. */
    it('offers no sort control for a non-sortable column', () => {
      const headers = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('thead th'),
      );

      expect(headers[0].querySelector('button')).toBeTruthy();
      expect(headers[1].querySelector('button')).toBeNull();
    });

    /**
     * NEVER MUTATES THE INPUT. Array.prototype.sort is in-place, so sorting
     * the rows signal's value directly would reorder the caller's array
     * without notifying anything reading it — a bug that only shows up in
     * whatever else happens to hold that array.
     */
    it('does not reorder the array it was given', () => {
      const original = [
        { name: 'grace', team: 'tooling' },
        { name: 'ada', team: 'platform' },
      ];
      host.rows.set(original);
      render();

      clickHeader('Name');

      expect(original.map((row) => row.name)).toEqual(['grace', 'ada']);
    });

    /** localeCompare with numeric, so row 10 sorts after row 9 rather than before 2. */
    it('sorts numbers inside strings the way a human reads them', () => {
      host.rows.set([
        { name: 'item 10', team: 'a' },
        { name: 'item 9', team: 'a' },
        { name: 'item 2', team: 'a' },
      ]);
      render();

      clickHeader('Name');

      expect(firstColumn()).toEqual(['item 2', 'item 9', 'item 10']);
    });
  });

  describe('searching', () => {
    beforeEach(() => {
      host.rows.set([
        { name: 'ada', team: 'platform' },
        { name: 'grace', team: 'tooling' },
      ]);
      render();
    });

    it('filters across every column, not just the first', () => {
      search('tooling');

      expect(firstColumn()).toEqual(['grace']);
    });

    it('ignores case', () => {
      search('ADA');

      expect(firstColumn()).toEqual(['ada']);
    });

    it('restores every row when cleared', () => {
      search('ada');
      expect(firstColumn().length).toBe(1);

      search('');
      expect(firstColumn().length).toBe(2);
    });

    it('can be hidden entirely', () => {
      host.searchable.set(false);

      expect(render().querySelector('input[type="search"]')).toBeNull();
    });
  });

  describe('paging', () => {
    beforeEach(() => {
      host.pageSize.set(2);
      host.rows.set([
        { name: 'a', team: '1' },
        { name: 'b', team: '2' },
        { name: 'c', team: '3' },
      ]);
      render();
    });

    function clickButton(label: string): void {
      const button = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLButtonElement>('button'),
      ).find((candidate) => candidate.textContent?.trim() === label);

      button!.click();
      fixture.detectChanges();
    }

    it('shows only one page at a time', () => {
      expect(firstColumn()).toEqual(['a', 'b']);
    });

    it('moves between pages', () => {
      clickButton('Next');
      expect(firstColumn()).toEqual(['c']);

      clickButton('Previous');
      expect(firstColumn()).toEqual(['a', 'b']);
    });

    it('hides the pager when everything fits on one page', () => {
      host.pageSize.set(50);

      expect(render().textContent).not.toContain('Page 1 of');
    });

    /**
     * THE INTERACTION WORTH TESTING. Filtering down to fewer rows while on a
     * later page would otherwise render an empty table — data present, screen
     * blank, nothing wrong anywhere obvious.
     */
    it('falls back to a valid page when a filter shrinks the results', () => {
      clickButton('Next');
      expect(firstColumn()).toEqual(['c']);

      search('a');

      expect(firstColumn()).toEqual(['a']);
    });

    /** A re-sort puts different rows first, so staying on page two hides the result. */
    it('returns to the first page after sorting', () => {
      clickButton('Next');
      expect(firstColumn()).toEqual(['c']);

      clickHeader('Name');

      expect(firstColumn()).toEqual(['a', 'b']);
    });
  });

  /** Nothing here may depend on Bootstrap's or DataTables' JavaScript — Q-009. */
  it('uses no plugin hooks', () => {
    host.rows.set([{ name: 'ada', team: 'platform' }]);
    const dom = render();

    expect(dom.querySelectorAll('[data-toggle]').length).toBe(0);
    expect(dom.querySelector('#dataTable')).toBeNull();
  });
});
