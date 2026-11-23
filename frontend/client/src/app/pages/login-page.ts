import { Component, computed, inject, input, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { CartService } from '../core/cart.service';
import { applyServerError, controlMessage } from '../core/form-errors';

/**
 * Sign in — TASK-123.
 *
 * NO TEMPLATE PAGE EXISTS FOR THIS. The vegefoods template ships index, shop,
 * product-single, cart, checkout, wishlist, about and contact, and neither a
 * login nor a register page (TASK-117's inventory, v11.26). So this is
 * assembled from the template's own vocabulary rather than ported: the
 * `.hero-wrap.hero-bread` heading band, `.ftco-section`, `.contact-form`, and
 * Bootstrap's `.is-invalid` / `.invalid-feedback` pair.
 *
 * LABELS, FOLLOWING checkout.html AND NOT contact.html. The contact form uses
 * placeholders alone for all four of its fields; checkout uses fourteen real
 * labels. A placeholder is not a label — it disappears the moment the shopper
 * types, and screen readers are not required to announce it — so a sign-in
 * form built the contact way is an accessibility failure. The one place the
 * template disagrees with itself, resolved towards the accessible half.
 *
 * `returnUrl` AND `expired` ARRIVE AS INPUTS, which works only because
 * TASK-121 passed `withComponentInputBinding()` to provideRouter: it binds
 * query parameters to inputs as well as route data. `expired` is the flag
 * TASK-122's refresh interceptor already sends when a refresh was refused.
 * They are strings, because query parameters always are.
 *
 * THE PAGE CANNOT TELL A LOCKED ACCOUNT FROM A WRONG PASSWORD, and must not
 * pretend to. CustomerLoginService throws InvalidCredentialsException for a
 * locked account, an inactive account AND a wrong password, all with the same
 * sentence — deliberate non-enumeration. docs/authentication.md documents a
 * five-failure fifteen-minute lockout, so the instinct to surface it is
 * natural and there is no signal to build it from.
 */
@Component({
  selector: 'app-login-page',
  imports: [ReactiveFormsModule, RouterLink],
  templateUrl: './login-page.html',
})
export class LoginPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly fb = inject(FormBuilder);
  private readonly cart = inject(CartService);

  /**
   * From ?returnUrl=, set by customerGuard.
   *
   * DECLARED NULLABLE WITH THE FALLBACK IN `returnTo`, AND NOT
   * `input<string>('/')`, WHICH DOES NOT WORK. Under
   * withComponentInputBinding a missing query parameter is BOUND AS
   * `undefined` — the binding overwrites the input's own default rather than
   * leaving it alone — so the declared '/' never survives a visit to plain
   * /login.
   *
   * THE ROUTER THEN HIDES IT. navigateByUrl(undefined) logs
   * "NG04018: Error parsing URL undefined. Falling back to '/' instead." and
   * goes to '/' anyway, which is the right destination by accident. So the
   * page behaves correctly while passing undefined to a typed string
   * parameter, and nothing visible is wrong. Caught by asserting the argument
   * rather than the outcome.
   */
  readonly returnUrl = input<string | undefined>(undefined);

  /** From ?expired=true, set by TASK-122's refresh interceptor. */
  readonly expired = input<string | undefined>(undefined);

  /** Where a successful sign-in goes. Never undefined. */
  protected readonly returnTo = computed(() => this.returnUrl() ?? '/');

  protected readonly banner = signal<string | null>(null);
  protected readonly submitting = signal(false);

  protected readonly form = this.fb.nonNullable.group({
    email: ['', [Validators.required, Validators.email]],
    password: ['', [Validators.required]],
  });

  /**
   * NO minLength ON THE PASSWORD HERE, unlike the register form. Signing in
   * must accept whatever the account was created with: an existing customer
   * whose password predates a policy change would otherwise be refused by the
   * form and never reach the server that would have let them in.
   */
  protected message(name: 'email' | 'password'): string | null {
    return controlMessage(this.form.get(name), name === 'email' ? 'Email' : 'Password');
  }

  protected invalid(name: 'email' | 'password'): boolean {
    return this.message(name) !== null;
  }

  protected submit(): void {
    this.banner.set(null);

    /*
     * markAllAsTouched is what makes the messages appear. Without it a shopper
     * pressing Sign In on an empty form gets nothing at all: the controls are
     * invalid but untouched, so every message is suppressed and the button
     * looks broken.
     */
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }

    const { email, password } = this.form.getRawValue();
    this.submitting.set(true);

    this.auth.login(email, password).subscribe({
      next: () => {
        this.submitting.set(false);

        /*
         * THE GUEST CART IS FOLDED IN HERE — TASK-126 claiming TASK-086's
         * merge, which no task owned. Without it a shopper who filled a basket
         * as a guest watches it empty the moment they sign in, which is the
         * loudest possible way for "cart changes survive" to be false.
         *
         * AFTER the tokens are stored, never alongside: merge is 401 without a
         * session (probed). Its failure is swallowed deliberately — a merge
         * that fails must not block a sign-in that succeeded, and the shopper
         * is better served landing where they meant to go than being held on
         * a login form by a cart problem.
         */
        this.cart.mergeAfterSignIn().subscribe({ error: () => undefined });

        void this.router.navigateByUrl(this.returnTo());
      },
      error: (error: unknown) => {
        this.submitting.set(false);
        if (!(error instanceof HttpErrorResponse)) {
          this.banner.set('Something went wrong. Please try again.');
          return;
        }

        const applied = applyServerError(error);
        for (const [control, text] of Object.entries(applied.fields)) {
          this.form.get(control)?.setErrors({ server: text });
        }
        this.banner.set(applied.banner);
      },
    });
  }
}
