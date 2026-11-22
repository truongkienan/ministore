import { HttpErrorResponse } from '@angular/common/http';

/**
 * The single error shape every MiniStore service returns — TASK-122.
 *
 * Mirrors `com.ministore.common.error.ErrorResponse`, whose own comment reads
 * "The single error shape returned by every service. Clients parse one format,
 * never a different one per service." This is the client half of that promise.
 *
 * `fieldErrors` IS OPTIONAL, NOT EMPTY, and that is the trap in this shape.
 * ErrorResponse is annotated `@JsonInclude(JsonInclude.Include.NON_NULL)`, so
 * the key is ABSENT rather than `[]` when there are no field errors — which
 * means code reading `body.fieldErrors.length` throws on every ordinary error,
 * and the thrown error replaces the message the user was meant to see.
 */
export interface ApiError {
  readonly timestamp?: string;
  readonly status: number;
  readonly code: string;
  readonly message: string;
  readonly path?: string;
  readonly correlationId?: string;
  readonly fieldErrors?: readonly { readonly field: string; readonly message: string }[];
}

/**
 * Shown when the server said nothing usable. Never a raw status code, and
 * never a stack trace: a shopper can act on "check your connection" and can do
 * nothing at all with "500".
 */
export const UNREACHABLE = 'We could not reach the store. Check your connection and try again.';
export const UNEXPECTED = 'Something went wrong. Please try again.';
export const SESSION_OVER = 'Your session has ended. Please sign in again.';

/**
 * The sentence to show a shopper for a failed request.
 *
 * THE 401 CASES WERE MEASURED, NOT ASSUMED — probed live against the running
 * stack, and the result changed this function. There are TWO kinds:
 *
 *   1. Spring Security's resource-server rejection, when the token is missing,
 *      expired or malformed. It carries **NO BODY AT ALL** — 0 bytes, headers
 *      only, with a WWW-Authenticate header. Confirmed on
 *      /api/v1/customers/me and /api/v1/orders/me.
 *   2. An application 401 from the auth endpoints, which DOES carry the
 *      envelope: `INVALID_CREDENTIALS` for a wrong password,
 *      `INVALID_REFRESH_TOKEN` for a dead refresh token.
 *
 * Without the first case handled, a session expiry renders "Something went
 * wrong. Please try again." — advice that cannot work, because trying again
 * with the same dead token fails identically.
 */
export function messageFor(error: HttpErrorResponse): string {
  /*
   * STATUS 0 IS THE COMMONEST FAILURE IN DEVELOPMENT AND CARRIES NO BODY AT
   * ALL: a network failure, a CORS rejection, or the gateway not running.
   * `error.error` is a ProgressEvent rather than an ApiError, so reading
   * `.message` off it yields undefined and renders the literal string
   * "undefined" to the shopper. Checked first, before anything touches the
   * body.
   */
  if (error.status === 0) {
    return UNREACHABLE;
  }

  const body: unknown = error.error;
  const envelope =
    typeof body === 'object' && body !== null ? (body as Partial<ApiError>) : null;
  const message = envelope?.message;
  const usable = typeof message === 'string' && message.trim().length > 0;

  /*
   * The measured case: a 401 whose body is empty, which is every expired or
   * missing token on a protected endpoint. Falls back to the envelope's own
   * message when there is one, so INVALID_CREDENTIALS still says "Email or
   * password is incorrect." rather than being overwritten by a session notice.
   */
  if (error.status === 401 && !usable) {
    return SESSION_OVER;
  }

  /*
   * A NON-OBJECT BODY IS NOT HYPOTHETICAL: a proxy's 502 page, or the gateway
   * answering with HTML before any service is reached, arrives as a string.
   * Guarded rather than cast, because `(body as ApiError).message` on a string
   * is undefined and lands in the same place as above.
   */
  return usable ? message : UNEXPECTED;
}

/**
 * The service's own error code, for callers that branch on it rather than
 * display it. Null when the body is not the standard envelope.
 *
 * TASK-123 onwards need this: a registration that fails on a duplicate email
 * is a field problem, and a sign-in that fails on a locked account is not —
 * the HTTP status alone does not distinguish them.
 */
export function codeFor(error: HttpErrorResponse): string | null {
  const body: unknown = error.error;
  if (typeof body !== 'object' || body === null) {
    return null;
  }

  const code = (body as Partial<ApiError>).code;
  return typeof code === 'string' && code.length > 0 ? code : null;
}

/**
 * Field errors keyed by field name, for reactive forms. Empty when the
 * response carries none — which, per the note above, is the usual case.
 */
export function fieldErrorsFor(error: HttpErrorResponse): Record<string, string> {
  const body: unknown = error.error;
  if (typeof body !== 'object' || body === null) {
    return {};
  }

  const fieldErrors = (body as Partial<ApiError>).fieldErrors;
  if (!Array.isArray(fieldErrors)) {
    return {};
  }

  return Object.fromEntries(
    fieldErrors
      .filter((entry) => typeof entry?.field === 'string' && typeof entry?.message === 'string')
      .map((entry) => [entry.field, entry.message]),
  );
}
