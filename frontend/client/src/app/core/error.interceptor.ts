import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { catchError, throwError } from 'rxjs';
import { messageFor } from './api-error';

/**
 * The last error the shopper should be told about — TASK-122.
 *
 * A SIGNAL RATHER THAN A TOAST LIBRARY, because Q-010 left this application
 * with no component library and no plugins, and because where the message
 * APPEARS is a page decision: a failed add-to-cart belongs beside the button,
 * a failed checkout belongs above the form. TASK-124 onwards read this.
 */
@Injectable({ providedIn: 'root' })
export class ErrorNotifier {
  private readonly current = signal<string | null>(null);

  /** The latest message, or null when nothing is outstanding. */
  readonly message = this.current.asReadonly();

  report(message: string): void {
    this.current.set(message);
  }

  clear(): void {
    this.current.set(null);
  }
}

/**
 * Maps the standard backend error body to something a shopper can act on —
 * TASK-122's third clause.
 *
 * OUTERMOST IN THE CHAIN, deliberately. app.config.ts registers
 * `[errorInterceptor, refreshInterceptor, authInterceptor]` and responses
 * travel back right to left, so this sees the error only AFTER the refresh
 * interceptor has had its attempt. A 401 that was transparently refreshed
 * never reaches here at all — which is exactly right, because the shopper
 * should not be told about a failure that was repaired.
 *
 * IT RE-THROWS, ALWAYS. Swallowing the error here would leave every caller's
 * `error` handler silent and components unable to distinguish success from
 * failure — the mechanism that runs, throws nothing, and does nothing.
 * Reporting is a side effect, not a substitute.
 *
 * THE MESSAGE COMES FROM THE SERVER WHERE THERE IS ONE. `common`'s
 * ErrorResponse carries a human sentence written by whoever wrote the rule —
 * "Email or password is incorrect.", "The refresh token is invalid or has
 * expired." — and those are better than anything a generic mapper would
 * invent. api-error.ts handles the cases where there is no usable body.
 */
export const errorInterceptor: HttpInterceptorFn = (request, next) => {
  const notifier = inject(ErrorNotifier);

  return next(request).pipe(
    catchError((error: unknown) => {
      if (error instanceof HttpErrorResponse) {
        notifier.report(messageFor(error));
      }

      return throwError(() => error);
    }),
  );
};
