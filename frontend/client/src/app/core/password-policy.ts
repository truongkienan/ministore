/**
 * The password length the forms ask for — TASK-123.
 *
 * TWELVE, WHICH IS WHAT `.env.example` AND `application.yml` BOTH SAY, and
 * deliberately NOT what this machine's server enforces. `infra/.env` sets
 * `CUSTOMER_PASSWORD_MIN_LENGTH=3`, so a developer's customer-auth-service
 * accepts a one-character password — probed, and the refusal message reads
 * "Password must be at least 3 characters."
 *
 * SO THE FORM IS STRICTER THAN THE DEVELOPMENT SERVER, AND THAT IS THE SAFE
 * DIRECTION. The reverse — a form that accepts less than the server does —
 * shows the shopper a request that passes validation and then fails, with the
 * real rule visible only in the response. Being stricter means the form
 * occasionally refuses something a dev box would have taken, which costs a
 * developer a longer test password and costs a real shopper nothing, since
 * production uses 12.
 *
 * WHEN THEY DISAGREE, THE SERVER'S OWN MESSAGE WINS. PASSWORD_TOO_SHORT
 * carries the server's actual minimum in its text, and the register page
 * routes it onto the password control rather than overwriting it with this
 * number. TASK-140 reached the same arrangement for the internal forms after
 * TASK-138 hard-coded 12 with a comment wrongly claiming it matched a server
 * floor (v11.19).
 *
 * ONE CONSTANT, read by both the validator and the hint, so the number a
 * shopper is told is necessarily the number being enforced.
 */
export const RECOMMENDED_MIN_LENGTH = 12;

/** The maximum is a bcrypt-era guard, not a policy: RegisterCustomerRequest
 *  declares `@Size(max = 128)` and says so. Mirrored rather than invented. */
export const MAX_LENGTH = 128;
