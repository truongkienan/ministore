/**
 * The customer's profile — TASK-131.
 *
 * TASK-080's shape, read off `CustomerProfileResponse` and confirmed live.
 */

/**
 * The three the database allows.
 *
 * `Gender` "matches ck_customers_gender exactly. An enum rather than a String
 * so a typo is a compile error here and a constraint violation there" — and the
 * client needs the same discipline for a harder reason: **an unknown value is a
 * 400 `MALFORMED_REQUEST` with NO `fieldErrors`** (probed). Jackson fails to
 * deserialize before bean validation runs, so there is no field to attach the
 * message to and the generic "The request could not be processed as sent."
 * is all a shopper would see. A `<select>` built from this list cannot produce
 * one.
 */
export const GENDERS = ['MALE', 'FEMALE', 'OTHER'] as const;

export type Gender = (typeof GENDERS)[number];

/**
 * What `GET /api/v1/customers/me` returns.
 *
 * `email` IS HERE AND NOT ON THE UPDATE REQUEST, and that asymmetry is the
 * contract rather than an omission: the address lives on the auth account in
 * customer-auth-service, and `UpdateProfileRequest` has no field for it. So the
 * form shows it and must not offer to change it — an editable email box would
 * be a control that accepts input, submits, reports success and changes
 * nothing.
 *
 * `phone`, `dateOfBirth`, `gender` AND `avatarUrl` ARE ALL NULLABLE, and all
 * four come back null on a freshly registered customer: the
 * `CustomerRegistered` consumer copies the email and the full name across and
 * nothing else (probed).
 */
export interface CustomerProfile {
  readonly id: string;
  readonly email: string;
  readonly fullName: string;
  readonly phone: string | null;
  readonly dateOfBirth: string | null;
  readonly gender: Gender | null;
  readonly avatarUrl: string | null;
  readonly createdAt: string;
  readonly updatedAt: string;
}

/**
 * What `PUT /api/v1/customers/me` accepts — and it is a FULL REPLACE, not a
 * patch. Every field is sent every time; omitting `fullName` is a 400
 * `VALIDATION_FAILED` rather than "leave it alone".
 *
 * AN EMPTY STRING MEANS CLEARED, NOT INVALID. The server's own helper is named
 * `blankToNull` — "an empty phone or avatar from a form means 'cleared', not
 * 'empty string'" — and `phone`'s pattern carries an explicit `|^$` branch for
 * it. Probed: `phone: ""` comes back `null`. So a shopper who empties the box
 * removes the number, which is what emptying a box should do.
 *
 * `dateOfBirth` IS A PLAIN DATE, NOT AN INSTANT — `LocalDate`, so 'YYYY-MM-DD'
 * with no time and no zone. Sending an ISO instant would be a 400 nobody can
 * read, and `toISOString()` on a Date is exactly the wrong thing to reach for.
 */
export interface ProfileUpdate {
  readonly fullName: string;
  readonly phone: string;
  readonly dateOfBirth: string | null;
  readonly gender: Gender | null;
  readonly avatarUrl: string;
}
