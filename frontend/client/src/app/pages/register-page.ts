import { Component, computed, inject, input, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { CartService } from '../core/cart.service';
import { applyServerError, controlMessage } from '../core/form-errors';
import { MAX_LENGTH, RECOMMENDED_MIN_LENGTH } from '../core/password-policy';

/**
 * Create an account — TASK-123.
 *
 * REGISTERING DOES NOT SIGN ANYONE IN. POST /register returns 201 with
 * {customerId, email} and no tokens at all — probed live — so this page calls
 * login() afterwards. Being handed a sign-in form seconds after choosing a
 * password reads as a failure, and the credentials are already in hand.
 *
 * THE TWO FAILURES ARE NOT THE SAME, which is why login's handler is NESTED
 * rather than appended to one pipeline. If register fails there is no account
 * and the form needs correcting. If register SUCCEEDS and the login then fails
 * — a network blip in the gap — the account exists, and telling that shopper
 * "registration failed" is a lie that sends them round to try again and hit
 * EMAIL_ALREADY_EXISTS on an account they already own. A single catchError
 * cannot distinguish them.
 *
 * THE PASSWORD MINIMUM IS THIS APP'S, NOT THIS MACHINE'S SERVER'S.
 * `infra/.env` sets CUSTOMER_PASSWORD_MIN_LENGTH=3, and the refusal message
 * confirms it: "Password must be at least 3 characters." The form asks for 12,
 * which is what `.env.example` and `application.yml` both default to. Stricter
 * than the dev server is the safe direction — see password-policy.ts.
 */
@Component({
  selector: 'app-register-page',
  imports: [ReactiveFormsModule, RouterLink],
  templateUrl: './register-page.html',
})
export class RegisterPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly fb = inject(FormBuilder);
  private readonly cart = inject(CartService);

  /**
   * Carried from the login page, which got it from customerGuard.
   *
   * NULLABLE WITH THE FALLBACK IN `returnTo`, for the reason login-page.ts
   * records: under withComponentInputBinding a missing query parameter is
   * bound as `undefined`, overwriting the input's own default, and
   * navigateByUrl(undefined) then falls back to '/' with only an NG04018 log
   * to show for it.
   */
  readonly returnUrl = input<string | undefined>(undefined);

  /** Where a successful registration goes. Never undefined. */
  protected readonly returnTo = computed(() => this.returnUrl() ?? '/');

  protected readonly minLength = RECOMMENDED_MIN_LENGTH;
  protected readonly banner = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  protected readonly submitting = signal(false);

  /**
   * Every constraint mirrors RegisterCustomerRequest rather than being
   * invented: email @NotBlank @Email @Size(max 255), fullName @NotBlank
   * @Size(max 150), password @Size(max 128) with the minimum configurable
   * server-side. Mirrored so the shopper is told before the round trip, not
   * instead of it.
   */
  protected readonly form = this.fb.nonNullable.group({
    fullName: ['', [Validators.required, Validators.maxLength(150)]],
    email: ['', [Validators.required, Validators.email, Validators.maxLength(255)]],
    password: [
      '',
      [
        Validators.required,
        Validators.minLength(RECOMMENDED_MIN_LENGTH),
        Validators.maxLength(MAX_LENGTH),
      ],
    ],
  });

  private readonly labels: Record<string, string> = {
    fullName: 'Full name',
    email: 'Email',
    password: 'Password',
  };

  protected message(name: 'fullName' | 'email' | 'password'): string | null {
    return controlMessage(this.form.get(name), this.labels[name]);
  }

  protected invalid(name: 'fullName' | 'email' | 'password'): boolean {
    return this.message(name) !== null;
  }

  protected submit(): void {
    this.banner.set(null);
    this.notice.set(null);

    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }

    const { fullName, email, password } = this.form.getRawValue();
    this.submitting.set(true);

    this.auth.register(email, password, fullName).subscribe({
      next: () => this.signInAfterRegistering(email, password),
      error: (error: unknown) => {
        this.submitting.set(false);
        this.report(error);
      },
    });
  }

  /**
   * The account exists by the time this runs. So a failure here is reported as
   * "created, now sign in" rather than as a registration error — the shopper
   * must not be told to do again the thing that already worked.
   */
  private signInAfterRegistering(email: string, password: string): void {
    this.auth.login(email, password).subscribe({
      next: () => {
        this.submitting.set(false);

        /* The same merge as the login page: a shopper who filled a basket as a
         * guest and then created an account must keep it. See login-page.ts. */
        this.cart.mergeAfterSignIn().subscribe({ error: () => undefined });

        void this.router.navigateByUrl(this.returnTo());
      },
      error: () => {
        this.submitting.set(false);
        this.notice.set('Your account was created. Please sign in to continue.');
      },
    });
  }

  private report(error: unknown): void {
    if (!(error instanceof HttpErrorResponse)) {
      this.banner.set('Something went wrong. Please try again.');
      return;
    }

    const applied = applyServerError(error);
    for (const [control, text] of Object.entries(applied.fields)) {
      this.form.get(control)?.setErrors({ server: text });
    }
    this.banner.set(applied.banner);
  }
}
