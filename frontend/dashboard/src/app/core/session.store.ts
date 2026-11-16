import { Injectable } from '@angular/core';

/**
 * THE KEY IS THE POINT OF THIS FILE — TASK-138.
 *
 * The task's third clause: "store the internal token under a distinct key so
 * client and dashboard sessions can never be confused in the same browser."
 *
 * IN DEVELOPMENT THE KEY IS NOT WHAT KEEPS THEM APART, and that is worth
 * knowing before anyone tries to verify it by running both apps. The client
 * sits on port 4200 and the dashboard on 4201 — different ORIGINS, so their
 * storage is already separate and any key at all would pass. It matters in
 * production, where NGINX serves both from one hostname, therefore one origin
 * and one store. SO THE SCENARIO THIS GUARDS AGAINST CANNOT BE REPRODUCED BY
 * STARTING TWO DEV SERVERS; what a test can hold is that this writes one
 * specific key and nothing else, which is the part that would regress.
 *
 * sessionStorage RATHER THAN localStorage, for two reasons:
 *
 *   1. The session dies with the tab. A dashboard is an internal tool and the
 *      machine may be shared; a closed window should not leave a usable admin
 *      token behind. The cost is a fresh login per tab, which for an admin
 *      console is a feature rather than friction.
 *   2. It puts the dashboard in a different STORE from the client app, not
 *      merely a different key within one. Distinctness stops depending on
 *      nobody choosing the same string.
 *
 * NEITHER STORE IS SAFE FROM XSS, and sessionStorage is not a security
 * improvement over localStorage in that respect — any script running on this
 * origin can read both. The genuine answer is an HttpOnly refresh cookie with
 * the access token in memory, which this cannot do yet: InternalAuthController
 * takes the refresh token in the request BODY, so moving it to a cookie is a
 * backend change and outside a frontend task.
 */
const SESSION_KEY = 'ministore.dashboard.session';

/**
 * Reserved for the client app, which TASK-147 onwards builds.
 *
 * Named here rather than there so the pair is chosen once, by someone looking
 * at both. Nothing in the dashboard reads it; a test asserts the dashboard
 * never writes it.
 */
export const CLIENT_SESSION_KEY = 'ministore.client.session';

/** What the dashboard keeps between requests. */
export interface DashboardSession {
  readonly accessToken: string;

  /**
   * Null during a forced password change.
   *
   * InternalLoginResponse.passwordChangeRequired issues no refresh token at
   * all — the access token is scoped to the password endpoint and lives five
   * minutes, so there is nothing to refresh.
   */
  readonly refreshToken: string | null;

  /** Absolute epoch milliseconds, derived from the response's expiresIn. */
  readonly expiresAt: number;

  /**
   * True when this token can do nothing but change the password.
   *
   * Stored rather than kept in memory so a page refresh mid-change still knows
   * the token cannot open the dashboard. Without it, F5 on /change-password
   * would look like an ordinary signed-in session holding no permissions.
   */
  readonly mustChangePassword: boolean;
}

@Injectable({ providedIn: 'root' })
export class SessionStore {
  /** The current session, or null when signed out. */
  read(): DashboardSession | null {
    const raw = sessionStorage.getItem(SESSION_KEY);
    if (raw === null) {
      return null;
    }

    try {
      const parsed = JSON.parse(raw) as Partial<DashboardSession>;

      // A stored value that is present but malformed is treated as signed out
      // rather than thrown, because the alternative is an app that cannot start
      // until someone clears their browser storage by hand.
      if (typeof parsed.accessToken !== 'string' || typeof parsed.expiresAt !== 'number') {
        return null;
      }

      return {
        accessToken: parsed.accessToken,
        refreshToken: typeof parsed.refreshToken === 'string' ? parsed.refreshToken : null,
        expiresAt: parsed.expiresAt,
        mustChangePassword: parsed.mustChangePassword === true,
      };
    } catch {
      return null;
    }
  }

  write(session: DashboardSession): void {
    sessionStorage.setItem(SESSION_KEY, JSON.stringify(session));
  }

  clear(): void {
    sessionStorage.removeItem(SESSION_KEY);
  }

  /** Whether a session exists and has not expired. */
  isValid(): boolean {
    const session = this.read();
    return session !== null && session.expiresAt > Date.now();
  }
}
