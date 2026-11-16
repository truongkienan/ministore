import { Component, inject, signal } from '@angular/core';
import { AbstractControl, FormBuilder, ReactiveFormsModule, ValidationErrors, Validators } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { SessionStore } from '../core/session.store';

/**
 * The forced password change — TASK-138.
 *
 * THIS SCREEN IS WHY TASK-138 IS DEMONSTRABLE ON A FRESH DATABASE. No migration
 * seeds an internal user; the only one that exists is BootstrapAdminRunner's,
 * created with must_change_password TRUE. So the first login always returns
 * InternalLoginResponse.passwordChangeRequired — a five-minute token with no
 * roles, no perms and no refresh token, scoped to the password endpoint alone.
 * Without this page the task's own expected result would need an UPDATE on
 * internal_users run by hand before it could be shown working.
 *
 * FIVE MINUTES IS THE WHOLE BUDGET, which is why the remaining time is on
 * screen. TokenService.PASSWORD_CHANGE_TTL is Duration.ofMinutes(5); run past
 * it and the POST fails on an expired token, and a user who was not told would
 * read that as the new password being rejected.
 */
@Component({
  selector: 'app-change-password-page',
  imports: [ReactiveFormsModule],
  templateUrl: './change-password-page.html',
})
export class ChangePasswordPage {
  private readonly auth = inject(AuthService);
  private readonly session = inject(SessionStore);
  private readonly router = inject(Router);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly form = this.formBuilder.nonNullable.group(
    {
      // Twelve, matching BootstrapAdminRunner's own floor — it throws
      // IllegalStateException below that length. Checking here as well means a
      // short password is refused before a round trip, not instead of one:
      // the server remains the authority.
      newPassword: ['', [Validators.required, Validators.minLength(12)]],
      confirmPassword: ['', Validators.required],
    },
    { validators: passwordsMatch },
  );

  protected readonly error = signal<string | null>(null);
  protected readonly submitting = signal(false);

  /** Whether a password-change session is actually in progress. */
  protected readonly inProgress = signal(this.session.read()?.mustChangePassword === true);

  protected submit(): void {
    if (this.form.invalid || this.submitting()) {
      this.form.markAllAsTouched();
      return;
    }

    this.submitting.set(true);
    this.error.set(null);

    this.auth.changePassword(this.form.getRawValue().newPassword).subscribe((result) => {
      this.submitting.set(false);

      if (!result.ok) {
        this.error.set(result.message ?? 'The password could not be changed.');
        return;
      }

      // Back to /login rather than into the dashboard. The endpoint answers 204
      // with no body, so there is no token to store, and the change-password
      // token never carried the roles and perms the shell needs. A fresh login
      // is the only way to pick them up.
      void this.router.navigate(['/login'], { queryParams: { changed: 'true' } });
    });
  }
}

/**
 * Confirmation must match.
 *
 * A FORM-LEVEL validator, not a field-level one, because it is the only way to
 * see both controls. Attached to the group in the constructor above; a
 * field-level version would have no access to its sibling and would silently
 * pass whatever it was given.
 */
function passwordsMatch(group: AbstractControl): ValidationErrors | null {
  const newPassword = group.get('newPassword')?.value;
  const confirmPassword = group.get('confirmPassword')?.value;

  return newPassword === confirmPassword ? null : { passwordsDiffer: true };
}
