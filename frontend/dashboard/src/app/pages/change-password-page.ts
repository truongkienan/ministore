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
/**
 * The client-side length hint, matching infra/.env.example's default.
 *
 * Exported so the template and TASK-140's user-creation form read the same
 * number rather than each hard-coding one — two forms drifting on a password
 * rule is the kind of difference nobody notices until one of them rejects
 * something the other accepted.
 */
export const RECOMMENDED_MIN_LENGTH = 12;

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
      /*
       * A HINT, NOT THE RULE, and the first version of this comment was wrong
       * about that — TASK-140 found it.
       *
       * It claimed twelve "matches BootstrapAdminRunner's own floor". There is
       * no floor to match: all three server paths — bootstrap, user creation
       * and this change — read `properties.passwordMinLength()`, which is
       * `${INTERNAL_PASSWORD_MIN_LENGTH:12}`. The default is twelve; this
       * project's own infra/.env sets 3, so on a developer machine the server
       * accepts passwords this form refuses.
       *
       * THE CLIENT CANNOT KNOW THE REAL MINIMUM — it is server configuration
       * exposed through no endpoint. So twelve stays as a sensible hint that
       * matches .env.example, and the mismatch runs in the safe direction:
       * stricter here than there, so nothing is let through that the server
       * would reject. When they disagree the server wins and says so —
       * PasswordTooShortException carries the real number, and the catch in
       * AuthService.changePassword surfaces its message verbatim.
       */
      newPassword: ['', [Validators.required, Validators.minLength(RECOMMENDED_MIN_LENGTH)]],
      confirmPassword: ['', Validators.required],
    },
    { validators: passwordsMatch },
  );

  protected readonly error = signal<string | null>(null);
  protected readonly submitting = signal(false);

  /** For the template, so the number appears once in this file. */
  protected readonly minLength = RECOMMENDED_MIN_LENGTH;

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
