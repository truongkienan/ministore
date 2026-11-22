import { formatPrice } from './money';

/**
 * Per-currency formatting — TASK-124.
 *
 * This file exists because of one real response. The single published product
 * in the development database is priced `125.5000` in **VND**, a currency with
 * no minor unit, and both Angular's currency pipe and a hard-coded `1.2-2`
 * digitsInfo render it "₫125.50" — wrong for the currency rather than merely
 * ugly, and exactly the kind of wrong that survives review.
 */
describe('formatPrice', () => {
  /**
   * THE CASE THAT PROMPTED THE FUNCTION. VND has no minor unit, so a correct
   * formatter emits no decimal separator at all.
   */
  it('gives VND no decimal places', () => {
    const formatted = formatPrice(125.5, 'VND');

    expect(formatted).not.toContain('.50');
    expect(formatted).not.toContain(',50');
    expect(formatted).toContain('126');
  });

  /** And still two for a currency that has them. */
  it('gives USD two decimal places', () => {
    const formatted = formatPrice(80, 'USD');

    expect(formatted).toMatch(/80[.,]00/);
  });

  it('gives JPY none either', () => {
    expect(formatPrice(1200, 'JPY')).not.toMatch(/[.,]00/);
  });

  /**
   * Intl THROWS a RangeError on a malformed code rather than falling back. A
   * tile whose currency field is corrupt must still render a price instead of
   * taking the whole grid down, and showing the raw code lets a shopper see
   * that something is wrong rather than reading a plausible wrong number.
   */
  it('survives a currency code Intl rejects', () => {
    expect(() => formatPrice(10, 'NOT-A-CODE')).not.toThrow();
    expect(formatPrice(10, 'NOT-A-CODE')).toContain('10');
    expect(formatPrice(10, 'NOT-A-CODE')).toContain('NOT-A-CODE');
  });

  it('formats zero rather than rendering nothing', () => {
    expect(formatPrice(0, 'USD')).toMatch(/0[.,]00/);
  });

  /**
   * CURRENCY IS PER PRODUCT, so two tiles on one page can legitimately differ
   * — Q-007's resolution makes it a per-variant attribute with no store-wide
   * setting. Formatting must therefore be a function of the pair, not of a
   * configured default.
   */
  it('formats the same amount differently per currency', () => {
    expect(formatPrice(100, 'USD')).not.toBe(formatPrice(100, 'VND'));
  });
});
