import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { API_BASE_URL } from '../core/api.config';
import { Movement, Page, StockRow } from '../core/inventory.service';
import { PermissionService } from '../core/permission.service';
import { InventoryPage } from './inventory-page';

const STOCK = `${API_BASE_URL}/api/v1/admin/stock`;

function row(overrides: Partial<StockRow> = {}): StockRow {
  return {
    variantId: '11111111-1111-1111-1111-111111111111',
    warehouseId: '22222222-2222-2222-2222-222222222222',
    warehouseCode: 'DEFAULT',
    quantityOnHand: 50,
    quantityReserved: 8,
    available: 42,
    reorderLevel: 5,
    belowReorderLevel: false,
    version: 1,
    updatedAt: '2026-11-19T09:00:00Z',
    ...overrides,
  };
}

function movement(overrides: Partial<Movement> = {}): Movement {
  return {
    id: 'm-1',
    variantId: row().variantId,
    warehouseId: row().warehouseId,
    type: 'RECEIPT',
    quantity: 50,
    referenceType: 'MANUAL',
    referenceId: '00000000-0000-0000-0000-000000000001',
    note: 'Delivery 4471',
    createdAt: '2026-11-19T09:00:00Z',
    ...overrides,
  };
}

function page<T>(content: T[]): Page<T> {
  return {
    content,
    page: 0,
    size: 100,
    totalElements: content.length,
    totalPages: 1,
    first: true,
    last: true,
  };
}

/**
 * Stock levels, adjustments and movement history — TASK-143.
 *
 * THE TESTS THAT MATTER: low stock is the SERVER's verdict rather than a local
 * comparison; the adjustment sends a signed DELTA rather than a new total; the
 * reason is required; and the refusal that names the reserved quantity reaches
 * the user, because it is the one that explains why a plausible number was
 * rejected.
 */
describe('InventoryPage', () => {
  let fixture: ComponentFixture<InventoryPage>;
  let dom: HTMLElement;
  let http: HttpTestingController;

  async function render(options: { permissions?: string[]; rows?: StockRow[] } = {}) {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });

    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(
      options.permissions ?? ['inventory:read', 'inventory:update'],
    );

    fixture = TestBed.createComponent(InventoryPage);
    fixture.detectChanges();

    http
      .expectOne(`${STOCK}?belowReorder=false&page=0&size=100`)
      .flush(page(options.rows ?? [row()]));
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;
  }

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  /** Scoped outside thead, since DataTable renders sort controls as buttons. */
  function buttonLabelled(label: string): HTMLButtonElement | undefined {
    return Array.from(dom.querySelectorAll<HTMLButtonElement>('button')).find(
      (candidate) =>
        candidate.closest('thead') === null && candidate.textContent?.trim().startsWith(label),
    );
  }

  function setInput(selector: string, value: string): void {
    const input = dom.querySelector<HTMLInputElement>(selector)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  function setSelect(selector: string, value: string): void {
    const select = dom.querySelector<HTMLSelectElement>(selector)!;
    select.value = value;
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
  }

  describe('the listing', () => {
    it('shows on hand, reserved and available', async () => {
      await render();

      expect(dom.textContent).toContain('50');
      expect(dom.textContent).toContain('8');
      expect(dom.textContent).toContain('42');
      expect(dom.textContent).toContain('DEFAULT');
    });

    /**
     * LOW STOCK IS THE SERVER'S VERDICT. `Inventory` defines it as
     * available <= reorderLevel, which counts reserved units as gone;
     * recomputing it here would be a second definition free to drift from the
     * one the filter query uses.
     */
    it('highlights a row the server marked below its reorder level', async () => {
      await render({ rows: [row({ available: 3, belowReorderLevel: true })] });

      expect(dom.querySelector('.badge-danger')?.textContent?.trim()).toBe('3');
      expect(dom.textContent).toContain('at or below reorder level');
    });

    /** And trusts the flag even when the numbers would suggest otherwise. */
    it('does not second-guess the flag', async () => {
      // available 42 against a reorder level of 5 looks healthy, but the
      // server said low — so the row is highlighted.
      await render({ rows: [row({ belowReorderLevel: true })] });

      expect(dom.querySelector('.badge-danger')).toBeTruthy();
    });

    it('asks the server to filter when low-stock-only is ticked', async () => {
      await render();

      dom.querySelector<HTMLInputElement>('#lowOnly')!.click();
      fixture.detectChanges();

      http.expectOne(`${STOCK}?belowReorder=true&page=0&size=100`).flush(page([]));
      fixture.detectChanges();

      expect(dom.textContent).toContain('Nothing is at or below its reorder level.');
    });

    it('hides the adjust action from a read-only account', async () => {
      await render({ permissions: ['inventory:read'] });

      expect(buttonLabelled('Adjust')).toBeUndefined();
      // History is a read, so it stays.
      expect(buttonLabelled('History')).toBeDefined();
    });
  });

  describe('adjusting', () => {
    async function openAdjust(rows?: StockRow[]) {
      await render(rows ? { rows } : {});
      buttonLabelled('Adjust')!.click();
      fixture.detectChanges();
    }

    /** THE EXPECTED RESULT's first half, from the page's side. */
    it('posts a signed delta with its reason', async () => {
      await openAdjust();

      setSelect('#adjustType', 'RECEIPT');
      setInput('#adjustQuantity', '50');
      setInput('#adjustReason', 'Delivery 4471');
      buttonLabelled('Apply adjustment')!.click();

      const request = http.expectOne({ method: 'POST', url: `${STOCK}/adjust` });
      expect(request.request.body).toEqual({
        variantId: row().variantId,
        type: 'RECEIPT',
        quantity: 50,
        reason: 'Delivery 4471',
      });

      request.flush(row({ quantityOnHand: 100, available: 92 }));
      http.expectOne(`${STOCK}?belowReorder=false&page=0&size=100`).flush(page([row()]));
      fixture.detectChanges();

      expect(dom.textContent).toContain('available is now 92');
    });

    it('sends a negative quantity for a correction', async () => {
      await openAdjust();

      setSelect('#adjustType', 'ADJUST');
      setInput('#adjustQuantity', '-3');
      setInput('#adjustReason', 'Damaged in storage');
      buttonLabelled('Apply adjustment')!.click();

      const request = http.expectOne({ method: 'POST', url: `${STOCK}/adjust` });
      expect((request.request.body as { quantity: number }).quantity).toBe(-3);
      expect((request.request.body as { type: string }).type).toBe('ADJUST');

      request.flush(row({ quantityOnHand: 47, available: 39 }));
      http.expectOne(`${STOCK}?belowReorder=false&page=0&size=100`).flush(page([row()]));
    });

    /** "requiring a reason" is the task's own wording. */
    it('refuses to submit without a reason', async () => {
      await openAdjust();

      setInput('#adjustQuantity', '10');
      buttonLabelled('Apply adjustment')!.click();
      fixture.detectChanges();

      // http.verify() in afterEach confirms nothing was sent.
      expect(dom.textContent).toContain('A reason is required.');
    });

    it('refuses zero without a round trip', async () => {
      await openAdjust();

      setInput('#adjustQuantity', '0');
      setInput('#adjustReason', 'Nothing');
      buttonLabelled('Apply adjustment')!.click();
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent).toContain('changes nothing');
    });

    it('refuses a negative receipt without a round trip', async () => {
      await openAdjust();

      setSelect('#adjustType', 'RECEIPT');
      setInput('#adjustQuantity', '-5');
      setInput('#adjustReason', 'Wrong label');
      buttonLabelled('Apply adjustment')!.click();
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent).toContain('must be positive');
    });

    /**
     * THE REFUSAL THAT EXPLAINS ITSELF. ck_inventories_reserved_within_stock
     * means units already promised to an order cannot be written off, and the
     * server's message names the reserved quantity — which is the part that
     * makes a rejected number make sense.
     */
    it('shows the server’s reserved-stock refusal verbatim', async () => {
      await openAdjust();

      setSelect('#adjustType', 'ADJUST');
      setInput('#adjustQuantity', '-45');
      setInput('#adjustReason', 'Write-off');
      buttonLabelled('Apply adjustment')!.click();

      http.expectOne({ method: 'POST', url: `${STOCK}/adjust` }).flush(
        {
          code: 'ADJUSTMENT_WOULD_BREAK_STOCK',
          message:
            'That leaves 5 on hand with 8 already reserved. On-hand stock cannot drop below what is reserved.',
        },
        { status: 409, statusText: 'Conflict' },
      );
      fixture.detectChanges();

      expect(dom.querySelector('.alert-danger')?.textContent).toContain('8 already reserved');
    });

    /** A delta's effect is previewed, so the sign's meaning is never guessed. */
    it('previews the resulting on-hand and available figures', async () => {
      await openAdjust();

      setInput('#adjustQuantity', '10');

      expect(dom.textContent).toContain('On hand 50 → 60');
      expect(dom.textContent).toContain('available 42 → 52');
    });

    /** The constraint is stated up front when anything is reserved. */
    it('warns that reserved units cannot be removed', async () => {
      await openAdjust();

      expect(dom.textContent).toContain('8 unit(s) are reserved');
    });

    it('says nothing about reservations when none exist', async () => {
      await openAdjust([row({ quantityReserved: 0, available: 50 })]);

      expect(dom.textContent).not.toContain('unit(s) are reserved');
    });
  });

  describe('movement history', () => {
    async function openHistory(movements: Movement[]) {
      await render();
      buttonLabelled('History')!.click();
      http
        .expectOne(`${STOCK}/movements?variantId=${row().variantId}&page=0&size=50`)
        .flush(page(movements));
      fixture.detectChanges();
    }

    /** THE EXPECTED RESULT's second half. */
    it('shows a manual movement with its reason and cause', async () => {
      await openHistory([movement()]);

      expect(dom.textContent).toContain('RECEIPT');
      expect(dom.textContent).toContain('+50');
      expect(dom.textContent).toContain('Delivery 4471');
      expect(dom.textContent).toContain('MANUAL');
    });

    /**
     * Quantities are stored signed by effect on sellable stock, so a
     * reservation reads as negative — and the colour follows the sign rather
     * than the type, which is why a release shows green.
     */
    it('signs and colours an order-caused movement', async () => {
      await openHistory([
        movement({
          id: 'm-2',
          type: 'RESERVE',
          quantity: -4,
          referenceType: 'ORDER',
          referenceId: 'ord-99',
          note: null,
        }),
      ]);

      const cell = Array.from(dom.querySelectorAll('td')).find(
        (td) => td.textContent?.trim() === '-4',
      );
      expect(cell).toBeTruthy();
      expect(cell!.classList.contains('text-danger')).toBe(true);
      expect(dom.textContent).toContain('ORDER');
      expect(dom.textContent).toContain('ord-99');
    });

    /** Automatic movements have no note, and an em dash beats a blank cell. */
    it('renders a missing reason as a dash', async () => {
      await openHistory([movement({ note: null })]);

      expect(dom.textContent).toContain('—');
    });

    it('explains an empty history', async () => {
      await openHistory([]);

      expect(dom.textContent).toContain('No movements recorded for this variant.');
    });
  });

  it('explains a failed stock load', async () => {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    TestBed.inject(PermissionService).grant(['inventory:read']);

    fixture = TestBed.createComponent(InventoryPage);
    fixture.detectChanges();
    http
      .expectOne(`${STOCK}?belowReorder=false&page=0&size=100`)
      .flush(null, { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();
    dom = fixture.nativeElement as HTMLElement;

    expect(dom.querySelector('.alert-danger')).toBeTruthy();
  });
});
