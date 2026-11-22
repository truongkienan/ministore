import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Pagination } from './pagination';

/**
 * The template's `.block-27` pager — TASK-124.
 *
 * PageResponse.page IS ZERO-BASED, "matching Spring Data's Pageable", while
 * the label a shopper reads is one-based. Getting that backwards shows "page
 * 0" or silently skips the first page, and both read as an off-by-one nobody
 * can locate.
 */
describe('Pagination', () => {
  let fixture: ComponentFixture<Pagination>;

  function render(page: number, totalPages: number) {
    fixture = TestBed.createComponent(Pagination);
    fixture.componentRef.setInput('page', page);
    fixture.componentRef.setInput('totalPages', totalPages);
    fixture.componentRef.setInput('first', page === 0);
    fixture.componentRef.setInput('last', page >= totalPages - 1);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  function labels(dom: HTMLElement): string[] {
    return Array.from(dom.querySelectorAll('.block-27 li')).map((li) =>
      li.textContent?.trim() ?? '',
    );
  }

  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [Pagination] }).compileComponents();
  });

  /**
   * A single page needs no pager. Rendering one is not harmless — it tells the
   * shopper there is more to see when there is not.
   */
  it('renders nothing for a single page', () => {
    const dom = render(0, 1);

    expect(dom.querySelector('.block-27')).toBeNull();
  });

  it('renders nothing for an empty result set', () => {
    const dom = render(0, 0);

    expect(dom.querySelector('.block-27')).toBeNull();
  });

  /** One-based labels over zero-based indices. */
  it('labels pages from one while indexing from zero', () => {
    const dom = render(0, 3);

    expect(labels(dom)).toEqual(['<', '1', '2', '3', '>']);
  });

  /**
   * The current page is a `<span>`, not an anchor — the template's own choice
   * and the correct one: the page you are on is not a destination, and a link
   * to it is a link that does nothing.
   */
  it('marks the current page as text rather than a link', () => {
    const dom = render(1, 3);

    const active = dom.querySelector('.block-27 li.active');
    expect(active?.querySelector('span')?.textContent?.trim()).toBe('2');
    expect(active?.querySelector('a')).toBeNull();
    expect(active?.querySelector('span')?.getAttribute('aria-current')).toBe('page');
  });

  /** Emits the INDEX, not the label — the difference is the whole hazard. */
  it('emits a zero-based index when a page is clicked', () => {
    const dom = render(0, 3);
    const emitted: number[] = [];
    fixture.componentInstance.pageChange.subscribe((index) => emitted.push(index));

    const links = Array.from(dom.querySelectorAll<HTMLAnchorElement>('.block-27 li a'));
    links.find((a) => a.textContent?.trim() === '3')!.click();

    expect(emitted).toEqual([2]);
  });

  it('does not navigate or leave a hash behind', () => {
    const dom = render(0, 3);
    const link = Array.from(dom.querySelectorAll<HTMLAnchorElement>('.block-27 li a')).find(
      (a) => a.textContent?.trim() === '2',
    )!;

    const event = new MouseEvent('click', { bubbles: true, cancelable: true });
    link.dispatchEvent(event);

    expect(event.defaultPrevented).toBe(true);
  });

  describe('the previous and next controls', () => {
    it('disables previous on the first page', () => {
      const dom = render(0, 3);
      const previous = dom.querySelector('.block-27 li')!;

      expect(previous.querySelector('a')).toBeNull();
      expect(previous.querySelector('span')?.textContent?.trim()).toBe('<');
    });

    it('disables next on the last page', () => {
      const dom = render(2, 3);
      const next = Array.from(dom.querySelectorAll('.block-27 li')).at(-1)!;

      expect(next.querySelector('a')).toBeNull();
    });

    it('steps by one from the middle', () => {
      const dom = render(1, 3);
      const emitted: number[] = [];
      fixture.componentInstance.pageChange.subscribe((index) => emitted.push(index));

      const items = Array.from(dom.querySelectorAll('.block-27 li'));
      items.at(0)!.querySelector('a')!.click();
      items.at(-1)!.querySelector('a')!.click();

      expect(emitted).toEqual([0, 2]);
    });
  });

  /**
   * A WINDOW, NOT EVERY PAGE. The template's five numbers are a coincidence of
   * its mock data; fifty numbers in a row is not navigation. The control stays
   * the same width wherever the shopper is, which is the point of clamping at
   * both ends rather than just centring.
   */
  describe('the window', () => {
    it('shows at most five numbers', () => {
      const dom = render(25, 50);

      const numbers = labels(dom).filter((label) => /^\d+$/.test(label));
      expect(numbers.length).toBe(5);
    });

    it('centres on the current page in the middle of a long run', () => {
      const dom = render(25, 50);

      expect(labels(dom).filter((l) => /^\d+$/.test(l))).toEqual(['24', '25', '26', '27', '28']);
    });

    /** Clamped, so it does not shrink to three near the start. */
    it('stays five wide at the beginning', () => {
      const dom = render(0, 50);

      expect(labels(dom).filter((l) => /^\d+$/.test(l))).toEqual(['1', '2', '3', '4', '5']);
    });

    it('stays five wide at the end', () => {
      const dom = render(49, 50);

      expect(labels(dom).filter((l) => /^\d+$/.test(l))).toEqual(['46', '47', '48', '49', '50']);
    });

    it('shows only what exists when there are fewer than five', () => {
      const dom = render(0, 2);

      expect(labels(dom).filter((l) => /^\d+$/.test(l))).toEqual(['1', '2']);
    });
  });
});
