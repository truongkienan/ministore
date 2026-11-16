import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService } from '../core/auth.service';

/**
 * The dashboard login — TASK-138, ported from the template's login.html.
 *
 * THREE DELIBERATE DEVIATIONS FROM THE TEMPLATE, each because the backend says
 * so rather than because a different design was preferred:
 *
 *   1. USERNAME, NOT EMAIL. The template asks for an email address with
 *      type="email"; InternalLoginRequest takes `username`. Submitting an email
 *      to it would simply not match an account, and the browser's own email
 *      validation would reject the perfectly valid username "admin" before any
 *      request was made.
 *
 *   2. "Need an account? Sign up!" IS GONE. There is no self-registration into
 *      the internal domain — internal accounts are created by an administrator
 *      through TASK-140's pages. The template's link pointed at register.html,
 *      and keeping it would advertise a route that must never exist for
 *      employees. This is the two-domain separation showing up in markup.
 *
 *   3. "Remember password" IS GONE. The session lives in sessionStorage and
 *      dies with the tab, so the checkbox would have nothing to change. A
 *      control that does nothing is worse than no control.
 *
 * THE PASSWORD-CHANGE BRANCH IS THE PATH YOU MEET FIRST, not a rare one. On a
 * fresh database the only internal user is BootstrapAdminRunner's, created with
 * must_change_password TRUE, so the first login ever performed lands on
 * /change-password rather than the dashboard.
 */
@Component({
  selector: 'app-login-page',
  imports: [ReactiveFormsModule],
  templateUrl: './login-page.html',
})
export class LoginPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly formBuilder = inject(FormBuilder);

  protected readonly form = this.formBuilder.nonNullable.group({
    username: ['', Validators.required],
    password: ['', Validators.required],
  });

  /** The server's message on a refused login, or null before one. */
  protected readonly error = signal<string | null>(null);

  protected readonly submitting = signal(false);

  protected submit(): void {
    if (this.form.invalid || this.submitting()) {
      // Marking touched is what makes the validation messages appear: an
      // untouched invalid control shows nothing, so without this a user
      // pressing Login on an empty form gets no response at all.
      this.form.markAllAsTouched();
      return;
    }

    this.submitting.set(true);
    this.error.set(null);

    const { username, password } = this.form.getRawValue();

    this.auth.login(username, password).subscribe((outcome) => {
      this.submitting.set(false);

      switch (outcome.kind) {
        case 'authenticated':
          void this.router.navigate(['/']);
          return;

        case 'password-change-required':
          void this.router.navigate(['/change-password']);
          return;

        case 'rejected':
          // Covers a wrong password, an unknown username, a locked or inactive
          // account AND a customer account — InternalLoginService answers all
          // of them with the same InvalidCredentialsException, on purpose.
          this.error.set(outcome.message);
          this.form.patchValue({ password: '' });
          return;
      }
    });
  }
}
