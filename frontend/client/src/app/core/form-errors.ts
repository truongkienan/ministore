import { AbstractControl } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { codeFor, fieldErrorsFor, messageFor } from './api-error';

/**
 * One sentence for one control — TASK-123.
 *
 * THE `server` KEY IS CHECKED FIRST AND HAS NO CLIENT EQUIVALENT. When the
 * backend refuses something the form could not know about — a taken email, a
 * password below the server's own minimum — the page writes its message onto
 * the control under this key. Checking it first means the server's wording
 * wins over any generic text here, which matters because the server's message
 * carries facts the client does not have: PASSWORD_TOO_SHORT names the actual
 * minimum, and on a developer machine that is 3 rather than the 12 the form
 * asks for.
 */
export function controlMessage(control: AbstractControl | null, label: string): string | null {
  if (control === null || control.valid || !(control.touched || control.dirty)) {
    return null;
  }

  const errors = control.errors ?? {};

  if (typeof errors['server'] === 'string') {
    return errors['server'];
  }
  if (errors['required'] !== undefined) {
    return `${label} is required.`;
  }
  if (errors['email'] !== undefined) {
    return 'Enter a valid email address.';
  }
  if (errors['minlength'] !== undefined) {
    const required = (errors['minlength'] as { requiredLength: number }).requiredLength;
    return `${label} must be at least ${required} characters.`;
  }
  if (errors['maxlength'] !== undefined) {
    const allowed = (errors['maxlength'] as { requiredLength: number }).requiredLength;
    return `${label} must be at most ${allowed} characters.`;
  }

  return `${label} is not valid.`;
}

/**
 * Where a server error belongs: on a control, or in the page banner.
 *
 * THREE FAILURE SHAPES COME BACK FROM THESE ENDPOINTS AND ONLY ONE ANNOUNCES
 * ITSELF AS A FIELD PROBLEM — all three probed live against the running stack.
 *
 *   VALIDATION_FAILED      400, WITH fieldErrors keyed by field name.
 *   EMAIL_ALREADY_EXISTS   409, NO fieldErrors. Belongs on `email`.
 *   PASSWORD_TOO_SHORT     400, NO fieldErrors. Belongs on `password`.
 *
 * The last two come from ConflictException and BusinessException, neither of
 * which goes through bean validation, so neither populates `fieldErrors` —
 * `@JsonInclude(NON_NULL)` means the key is absent entirely. Without this
 * mapping a shopper whose email is taken reads "An account with that email
 * address already exists." in a page-level banner and has to work out for
 * themselves which of three boxes to change.
 *
 * ANYTHING UNRECOGNISED STAYS A BANNER, which is the right default: a failure
 * this page does not understand must not be attributed to a guessed field.
 */
const FIELD_BY_CODE: Record<string, string> = {
  EMAIL_ALREADY_EXISTS: 'email',
  PASSWORD_TOO_SHORT: 'password',
};

export interface AppliedError {
  /** Control name -> message, to write onto the form. */
  readonly fields: Record<string, string>;

  /** Page-level message, or null when every part of it landed on a field. */
  readonly banner: string | null;
}

export function applyServerError(error: HttpErrorResponse): AppliedError {
  const fields = fieldErrorsFor(error);
  if (Object.keys(fields).length > 0) {
    return { fields, banner: null };
  }

  const control = FIELD_BY_CODE[codeFor(error) ?? ''];
  if (control !== undefined) {
    return { fields: { [control]: messageFor(error) }, banner: null };
  }

  return { fields: {}, banner: messageFor(error) };
}
