import { TestBed } from '@angular/core/testing';
import { Breadcrumb } from './breadcrumb';

/**
 * That the trail marks where you are — TASK-137.
 *
 * One behaviour, one regression it can have: `.active` on the last crumb and
 * nowhere else. Dropping `let last = $last` renders every crumb, throws
 * nothing, and silently stops telling the user which page they are on.
 */
describe('Breadcrumb', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [Breadcrumb] }).compileComponents();
  });

  async function render(trail: readonly string[]) {
    const fixture = TestBed.createComponent(Breadcrumb);
    fixture.componentRef.setInput('trail', trail);
    await fixture.whenStable();
    fixture.detectChanges();

    return Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('li.breadcrumb-item'),
    );
  }

  it('renders one item per crumb, in order', async () => {
    const items = await render(['MiniStore dashboard', 'Orders']);
    expect(items.map((li) => li.textContent?.trim())).toEqual(['MiniStore dashboard', 'Orders']);
  });

  it('marks only the last crumb active', async () => {
    const items = await render(['MiniStore dashboard', 'Commerce', 'Orders']);

    expect(items.map((li) => li.classList.contains('active'))).toEqual([false, false, true]);
  });

  it('marks a single crumb active, since it is also the last', async () => {
    const items = await render(['Dashboard']);
    expect(items[0].classList.contains('active')).toBe(true);
  });

  it('renders an empty ol rather than failing on an empty trail', async () => {
    expect(await render([])).toEqual([]);
  });
});
