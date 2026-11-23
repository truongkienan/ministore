/**
 * address-service's hierarchy and customer-service's address book — TASK-128,
 * copied from live responses.
 */

/**
 * THREE TIERS, NOT FOUR. TASK-128's description asks for "cascading country,
 * province, district, and ward dropdowns", but the DISTRICT TIER NO LONGER
 * EXISTS: v7.2 records that Vietnam's 2025 administrative reform abolished it
 * and address-service's V2 dropped the table. The endpoints are
 * /countries, /countries/{code}/provinces and /provinces/{code}/wards.
 *
 * The fourth stale clause in Phase 12, after TASK-119's script registration,
 * TASK-121's "modules" and TASK-124's "search endpoint".
 */
export interface Country {
  readonly code: string;
  readonly name: string;
  readonly phoneCode: string;
}

export interface Province {
  readonly code: string;
  readonly name: string;
  readonly type: string;
}

/**
 * `type` IS LITERALLY "DEV-FIXTURE" IN DEVELOPMENT, which is the invented data
 * announcing itself. TASK-053's Stages B and C are blocked on the published
 * CSVs, so `infra/postgres/dev-seed/01-address-hierarchy-dev.sql` stands in
 * with four wards whose codes v9.6 records as INVENTED. So the cascade works
 * against one country, two provinces and a handful of wards, and no further.
 */
export interface Ward {
  readonly code: string;
  readonly name: string;
  readonly type: string;
}

/**
 * A saved address — customer-service's AddressResponse.
 *
 * IT CARRIES THE RESOLVED NAMES, so the page renders those rather than
 * re-resolving codes. The server resolves them on write precisely so that
 * "rendering one address needs four names" never becomes four cross-service
 * calls (database-design.md, via v7.2).
 *
 * THE CODES ARE CANONICAL ZERO-PADDED STRINGS HERE — `provinceCode: "01"` —
 * while the ward RESOLVE endpoint returns the same value as a NUMBER
 * (`provinceCode: 1`). Both were probed. AddressRequest accepts either on the
 * way in, because "Jackson coerces '00001' to 1", and its own comment calls
 * the asymmetry deliberate. The hazard is entirely client-side: comparing a
 * resolve response against a list response to preselect a dropdown fails,
 * because `1 !== '01'`.
 */
export interface CustomerAddress {
  readonly id: string;
  readonly recipientName: string;
  readonly phone: string;
  readonly line1: string;
  readonly wardCode: string;
  readonly wardName: string;
  readonly provinceCode: string;
  readonly provinceName: string;
  readonly countryCode: string;
  readonly countryName: string;
  readonly isDefault: boolean;
  readonly createdAt: string;
  readonly updatedAt: string;
}

/**
 * What a new address needs.
 *
 * ALL THREE CODES ARE REQUIRED even though the ward alone identifies the
 * others, and the DTO explains why: "it lets the server detect a client
 * working from stale hierarchy data, which is not hypothetical here —
 * Vietnam's 2025 reform moved wards between provinces". A mismatch is a 400
 * naming the truth rather than a generic refusal.
 *
 * NO NAMES ARE SENT. "Those are the server's to resolve from address-service —
 * taking them from the client would let a caller store 'Ward 1, Hanoi' against
 * a ward code in Da Nang."
 *
 * Codes go out as NUMBERS because the request declares them Integer; the list
 * endpoints hand out zero-padded strings, so they are parsed on the way.
 */
export interface NewAddress {
  readonly recipientName: string;
  readonly phone: string;
  readonly line1: string;
  readonly wardCode: number;
  readonly provinceCode: number;
  readonly countryCode: string;
  readonly isDefault: boolean;
}
