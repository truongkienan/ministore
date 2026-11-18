import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Observable, catchError, finalize, map, of, shareReplay, tap } from 'rxjs';
import { INTERNAL_AUTH } from './api.config';
import { permissionsIn, usernameIn } from './jwt';
import { PermissionService } from './permission.service';
import { SessionStore } from './session.store';

/** internal-identity-service's InternalLoginResponse, as it arrives. */
interface InternalLoginResponse {
  readonly accessToken: string;
  readonly refreshToken: string | null;
  readonly tokenType: string;
  readonly expiresIn: number;
  readonly mustChangePassword: boolean;
}

/**
 * WHAT A LOGIN CAN DO, and there are three of these rather than two.
 *
 * The third is not an edge case — it is the only path available on a fresh
 * database. BootstrapAdminRunner creates the first administrator with
 * must_change_password TRUE and logs that it did, and no migration seeds any
 * other internal user, so the very first login anyone performs returns a
 * five-minute token carrying no roles and no perms.
 */
export type LoginOutcome =
  | { readonly kind: 'authenticated' }
  | { readonly kind: 'password-change-required' }
  | { readonly kind: 'rejected'; readonly message: string };

/**
 * Internal authentication for the dashboard — TASK-138.
 *
 * ON "a customer account is rejected at the dashboard login": THERE IS NO CHECK
 * HERE, AND THERE IS NONE IN THE BACKEND EITHER. InternalLoginService looks the
 * username up in internal_users and nowhere else, so a customer — who exists in
 * customer-auth-service's own table in its own database — is simply not found.
 * The lookup returns empty, the service hashes the password anyway so the
 * timing matches a real account, and it throws InvalidCredentialsException.
 * A customer account is therefore rejected indistinguishably from a typo, which
 * is correct: there is nothing to reject because there is nothing to find.
 * Adding a "is this a customer?" branch here would be security theatre over a
 * guarantee that already holds by construction.
 *
 * The vector worth defending against is a browser holding BOTH tokens, and the
 * defence is SessionStore's key plus the separate signing keys described in
 * docs/authentication.md — not anything in this file.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly session = inject(SessionStore);
  private readonly permissions = inject(PermissionService);

  private readonly currentUsername = signal<string | null>(null);

  /**
   * The refresh in progress, if any — see refresh() for why it is shared.
   *
   * Not a signal: nothing renders from it, and every reader is inside an
   * interceptor deciding whether to join or start one.
   */
  private refreshInFlight: Observable<boolean> | null = null;

  /** The signed-in username, for the topnav. Null when signed out. */
  readonly username = computed(() => this.currentUsername());

  /**
   * Whether a usable dashboard session exists.
   *
   * A password-change session is deliberately NOT signed in: its token opens
   * nothing but the password endpoint, so treating it as a session would put a
   * user inside a shell where every request 401s.
   */
  readonly isSignedIn = computed(() => this.permissions.isLoaded());

  login(username: string, password: string): Observable<LoginOutcome> {
    return this.http
      .post<InternalLoginResponse>(INTERNAL_AUTH.login, { username, password })
      .pipe(
        map((response) => this.accept(response)),
        catchError((error: unknown) => of(this.reject(error))),
      );
  }

  /**
   * Completes a forced password change using the scoped token.
   *
   * On success the session is cleared and the caller sends the user back to
   * log in properly. It would be possible to issue them a real token here
   * instead, but the endpoint returns 204 with no body — there is no token to
   * store — and a fresh login is the honest way to pick up the roles and perms
   * the change-password token never carried.
   */
  changePassword(newPassword: string): Observable<{ readonly ok: boolean; readonly message?: string }> {
    const token = this.session.read()?.accessToken;

    if (token === undefined) {
      return of({ ok: false, message: 'That password-change session has expired. Sign in again.' });
    }

    return this.http
      .post<void>(
        INTERNAL_AUTH.password,
        { newPassword },
        { headers: { Authorization: `Bearer ${token}` } },
      )
      .pipe(
        tap(() => this.clearLocally()),
        map(() => ({ ok: true })),
        catchError((error: unknown) => of({ ok: false, message: messageFrom(error) })),
      );
  }

  /**
   * Exchanges the refresh token for a fresh access token — TASK-141, closing a
   * gap TASK-138 left.
   *
   * TASK-138 STORED THE REFRESH TOKEN AND NEVER USED IT. The access token
   * lives 15 minutes (INTERNAL_ACCESS_TOKEN_TTL=PT15M) and the refresh token
   * 12 hours, so a dashboard session was dying after a quarter of an hour
   * while a half-day credential sat unused in sessionStorage — and
   * authInterceptor's 401 handler then signed the user out mid-task.
   *
   * IT ALSO RE-READS PERMISSIONS, which is what makes TASK-141's expected
   * result true. InternalTokenRefreshService calls findRoleNames and
   * findPermissionCodes against the database on every refresh rather than
   * copying the old claims, so a role whose permissions changed reaches its
   * members on their next refresh instead of at their next sign-in.
   *
   * ONE REFRESH AT A TIME, AND THE SHARED OBSERVABLE IS THE WHOLE POINT. Four
   * table requests failing together would otherwise each post the same
   * refresh token; the first success ROTATES it, so the other three would
   * present a revoked credential and sign the user out — a bug that only
   * appears when more than one request is in flight, which is exactly what a
   * page of panels does.
   */
  refresh(): Observable<boolean> {
    const inFlight = this.refreshInFlight;
    if (inFlight !== null) {
      return inFlight;
    }

    const refreshToken = this.session.read()?.refreshToken;

    if (refreshToken === null || refreshToken === undefined) {
      return of(false);
    }

    const request = this.http
      .post<InternalLoginResponse>(INTERNAL_AUTH.refresh, { refreshToken })
      .pipe(
        map((response) => {
          // Not `accept`: a refresh response never carries
          // mustChangePassword true, and routing through the password-change
          // branch would clear the perms it just re-read.
          this.session.write({
            accessToken: response.accessToken,
            refreshToken: response.refreshToken,
            expiresAt: Date.now() + response.expiresIn * 1000,
            mustChangePassword: false,
          });

          this.permissions.grant(permissionsIn(response.accessToken));
          this.currentUsername.set(usernameIn(response.accessToken));
          return true;
        }),
        catchError(() => {
          // The refresh token is expired or revoked; the session is genuinely
          // over. Clearing here rather than leaving a dead token behind.
          this.clearLocally();
          return of(false);
        }),
        // finalize rather than tap, so the slot is released on failure too —
        // otherwise one failed refresh would block every later attempt.
        finalize(() => (this.refreshInFlight = null)),
        shareReplay({ bufferSize: 1, refCount: false }),
      );

    this.refreshInFlight = request;

    // Subscribe once here so the request actually goes out even if the first
    // caller unsubscribes: shareReplay with refCount false keeps the result
    // for the others waiting on it.
    request.subscribe({ error: () => undefined });

    return request;
  }

  /**
   * Signs out, revoking the refresh token server-side when there is one.
   *
   * THE LOCAL CLEAR HAPPENS WHETHER OR NOT THE CALL SUCCEEDS. A failed revoke
   * must not leave the user holding a usable token in a browser they believe
   * they signed out of — the server-side revoke is the better outcome, not the
   * precondition.
   */
  logout(): Observable<void> {
    const refreshToken = this.session.read()?.refreshToken;
    this.clearLocally();

    if (refreshToken === null || refreshToken === undefined) {
      return of(undefined);
    }

    return this.http
      .post<void>(INTERNAL_AUTH.logout, { refreshToken })
      .pipe(catchError(() => of(undefined)));
  }

  /**
   * Re-establishes permissions from a stored session, on application start.
   *
   * THIS IS WHAT MAKES F5 KEEP YOU SIGNED IN. PermissionService holds its set
   * in memory, so without this the token would survive a refresh while the
   * navigation came back empty — a signed-in user looking at a dashboard with
   * no menu, which is precisely the "runs, throws nothing, does nothing" shape.
   *
   * Replaces providePlaceholderPermissions from TASK-137.
   */
  restore(): void {
    const session = this.session.read();

    if (session === null || session.mustChangePassword || session.expiresAt <= Date.now()) {
      // An expired or change-scoped session is cleared rather than kept, so the
      // login page is reached with nothing stale behind it.
      if (session !== null) {
        this.clearLocally();
      }
      return;
    }

    this.permissions.grant(permissionsIn(session.accessToken));
    this.currentUsername.set(usernameIn(session.accessToken));
  }

  private accept(response: InternalLoginResponse): LoginOutcome {
    this.session.write({
      accessToken: response.accessToken,
      refreshToken: response.refreshToken,
      expiresAt: Date.now() + response.expiresIn * 1000,
      mustChangePassword: response.mustChangePassword,
    });

    if (response.mustChangePassword) {
      // No grant: the token carries no perms, and granting an empty set would
      // flip PermissionService.isLoaded's meaning from "signed in" to "tried".
      return { kind: 'password-change-required' };
    }

    this.permissions.grant(permissionsIn(response.accessToken));
    this.currentUsername.set(usernameIn(response.accessToken));
    return { kind: 'authenticated' };
  }

  private reject(error: unknown): LoginOutcome {
    // Nothing is stored on a failed login. Asserting this is worth a test: a
    // page that shows an error while a token quietly persists looks correct and
    // leaves a session behind.
    this.clearLocally();
    return { kind: 'rejected', message: messageFrom(error) };
  }

  private clearLocally(): void {
    this.session.clear();
    this.permissions.revoke();
    this.currentUsername.set(null);
  }
}

/**
 * The message to show the user, from common's ErrorResponse where there is one.
 *
 * Deliberately falls back to a generic line rather than surfacing a raw status
 * or stack: INVALID_CREDENTIALS already says "Username or password is
 * incorrect.", which is the wording that keeps an unknown username and a wrong
 * password indistinguishable — the same reason InternalLoginService hashes a
 * password it has no account for.
 */
function messageFrom(error: unknown): string {
  const body = (error as { error?: { message?: unknown } } | null)?.error;

  if (body !== undefined && body !== null && typeof body.message === 'string') {
    return body.message;
  }

  const status = (error as { status?: unknown } | null)?.status;

  return status === 0
    ? 'Could not reach the server. Check that the API gateway is running.'
    : 'Sign-in failed. Try again.';
}
