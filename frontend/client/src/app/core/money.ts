/**
 * Per-product price formatting — TASK-124.
 *
 * THE CURRENCY IS A PER-PRODUCT FIELD, NOT A STORE SETTING, and that is a
 * recorded design rather than an accident: Q-007's currency half is already
 * answered — currency is a per-variant ISO 4217 attribute, a cart adopts its
 * first item's and refuses mixed, and there is NO single store currency to
 * configure. So a tile formats its own price from its own currency code.
 *
 * AND THE MINOR UNIT IS NOT ALWAYS TWO, which is why this is a function rather
 * than a `| currency:'USD'` pipe call. The one published product in the
 * development database is priced `125.5000` in **VND**, a currency with NO
 * minor unit at all. Angular's currency pipe and a hard-coded `1.2-2`
 * digitsInfo both render "₫125.50" — wrong for the currency rather than
 * merely ugly, and the kind of wrong a reviewer reads straight past.
 *
 * Intl knows the right number of digits for every ISO 4217 code, so this asks
 * it instead of deciding. VND formats with none, JPY with none, USD with two,
 * and a currency with three gets three.
 */
export function formatPrice(amount: number, currency: string): string {
  try {
    return new Intl.NumberFormat(undefined, { style: 'currency', currency }).format(amount);
  } catch {
    /*
     * Intl THROWS on a malformed currency code — RangeError, not a silent
     * fallback. A tile whose currency field is corrupt must still render a
     * price rather than taking the whole grid down with it, so the code is
     * shown alongside the number and the shopper can see something is off.
     */
    return `${amount} ${currency}`;
  }
}
