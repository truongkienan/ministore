import { Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { AuthService } from '../core/auth.service';

/**
 * The 403 page — TASK-139, ported from the template's 401.html.
 *
 * THE TEMPLATE SAYS 401 AND THIS PAGE SAYS 403, DELIBERATELY. TASK-134 mapped
 * 401.html to this route, and the task description calls it "the 403 page" —
 * both are describing the same screen, but only one of them matches what the
 * server does. 403 is what actually comes back: during TASK-138 a token with
 * no authority was presented to `GET /api/v1/internal/users` and answered 403,
 * not 401. The distinction is real — 401 means "I do not know who you are",
 * 403 means "I know, and no" — and a user who reaches this page is in the
 * second case. They are signed in; they simply may not have this.
 *
 * So the layout, the ids and the styling are the template's (#layoutError is
 * already in the built stylesheet — TASK-136 copied layout/_error.scss with
 * the other thirteen), and only the number and wording changed.
 *
 * NO FOOTER LINKS. The template's error footer carries "Privacy Policy" and
 * "Terms & Conditions" as href="#" — storefront furniture on an internal tool,
 * pointing nowhere. Dropped rather than reproduced inert, which is the shape
 * TASK-137 was caught by.
 */
@Component({
  selector: 'app-unauthorised-page',
  imports: [RouterLink],
  template: `
    <div id="layoutError">
      <div id="layoutError_content">
        <main>
          <div class="container">
            <div class="row justify-content-center">
              <div class="col-lg-6">
                <div class="text-center mt-4">
                  <h1 class="display-1">403</h1>
                  <p class="lead">Not permitted</p>

                  @if (username()) {
                    <p>
                      Your account ({{ username() }}) does not hold the permission this page
                      requires. An administrator can grant it.
                    </p>
                  } @else {
                    <p>Your account does not hold the permission this page requires.</p>
                  }

                  <!--
                    routerLink, not href. An href="/" reloads the whole
                    application and throws away the in-memory permission set,
                    which would send the user to /login — looking like the 403
                    had signed them out.
                  -->
                  <a routerLink="/">
                    <i class="fas fa-arrow-left mr-1"></i>
                    Return to Dashboard
                  </a>
                </div>
              </div>
            </div>
          </div>
        </main>
      </div>
    </div>
  `,
})
export class UnauthorisedPage {
  private readonly auth = inject(AuthService);

  /** Named so the user can tell which account was refused. */
  protected readonly username = this.auth.username;
}
