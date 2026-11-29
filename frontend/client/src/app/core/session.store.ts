import { Injectable, computed, signal } from '@angular/core';

/* =============================================================================
   THE SPLIT IS THE POINT OF THIS FILE — TASK-122, COMPLETED BY TASK-209.
   =============================================================================

   docs/authentication.md line 124 specifies the client's storage: "The access
   token is held in memory only — never `localStorage`, which is readable by
   any injected script. The refresh token is an `HttpOnly; Secure;
   SameSite=Strict` cookie, unreadable by JavaScript entirely."

   BOTH HALVES ARE NOW HONOURED. The first always was. The second could not be
   until TASK-209 made customer-auth-service issue the cookie: before that,
   `/login` returned the refresh token in its JSON body and `/refresh` read it
   from the request body, so this app had nowhere to keep it but `localStorage`
   — for its full thirty-day life. v11.31 recorded that deviation and its cost
   plainly rather than presenting it as compliance.

   SO THERE IS NO REFRESH TOKEN IN THIS FILE AT ALL ANY MORE, and that is the
   whole change: not a safer place to put it, no place. The browser holds it in
   a cookie this code cannot read, and `AuthService` sends it by setting
   `withCredentials` rather than by attaching anything.

   WHAT REMAINS IN localStorage IS A BOOLEAN, AND IT IS NOT A CREDENTIAL.
   `restore()` has to decide whether to attempt a refresh at startup, and it can
   no longer look at a token to find out. Attempting it unconditionally would
   mean every anonymous visitor to the storefront posts /refresh and collects a
   401 before the first page renders — most visitors are anonymous, so that is a
   wasted round trip on the common path. The hint records only "a session
   existed in this browser": knowing it buys an attacker nothing, and the worst
   a tampered value can do is cause one pointless request or skip one, after
   which the shopper signs in as normal.

   THE KEY IS THE ONE THE DASHBOARD RESERVED. TASK-138 chose
   `ministore.client.session` for this app and asserted the dashboard never
   writes it. It is reused rather than renamed so that reservation still holds,
   and because in production NGINX serves both apps from one hostname and
   therefore one store.
   ============================================================================= */

/**
 * NOT A TOKEN. A boolean hint that a session existed — see the header.
 *
 * The key is unchanged from when it held the token, so a shopper upgrading
 * finds their old JSON there. `hasSession()` reads it with `=== true`, so the
 * stale `{"refreshToken":"..."}` object is simply falsy and the next sign-in
 * overwrites it. The old token's value is never read again by anything.
 */
const SESSION_HINT_KEY = 'ministore.client.session';

export interface AccessToken {
  readonly value: string;

  /** Absolute epoch milliseconds, derived from the response's expiresIn. */
  readonly expiresAt: number;
}

@Injectable({ providedIn: 'root' })
export class SessionStore {
  /**
   * In memory, and deliberately nowhere else. Lost on reload BY DESIGN — see
   * `AuthService.restore()`, which exchanges the surviving refresh token for a
   * new one before the first render.
   */
  private readonly token = signal<AccessToken | null>(null);

  /**
   * Whether a usable access token is held right now.
   *
   * Checks expiry rather than mere presence: a token held past its 15 minutes
   * is not a session, and treating it as one means every request 401s while
   * the UI claims the shopper is signed in.
   */
  readonly isSignedIn = computed(() => {
    const current = this.token();
    return current !== null && current.expiresAt > Date.now();
  });

  accessToken(): string | null {
    return this.token()?.value ?? null;
  }

  setAccessToken(value: string, expiresInSeconds: number): void {
    this.token.set({ value, expiresAt: Date.now() + expiresInSeconds * 1000 });
  }

  /**
   * Whether a session existed in this browser — NOT whether one is valid.
   *
   * Only `restore()` should consult this, and only to decide whether a refresh
   * attempt is worth making. The authoritative answer comes from the server:
   * the cookie may have expired and the token may have been revoked, and this
   * flag cannot know either.
   *
   * `=== 'true'` rather than a truthiness check, which also handles the upgrade
   * path for free: a shopper arriving with the old `{"refreshToken":"..."}`
   * JSON under this key reads as no session, signs in once, and the value is
   * overwritten. The old token is never read by anything again.
   */
  hasSession(): boolean {
    try {
      return localStorage.getItem(SESSION_HINT_KEY) === 'true';
    } catch {
      /*
       * Safari's private mode THROWS on localStorage rather than returning
       * null. "No session" is the safe direction: the shopper loses a startup
       * shortcut, where a thrown error inside an awaited app initializer would
       * stop the application booting at all.
       */
      return false;
    }
  }

  /** Records that a session now exists. Called after a successful sign-in. */
  rememberSession(): void {
    try {
      localStorage.setItem(SESSION_HINT_KEY, 'true');
    } catch {
      // Private mode again. The session works for this tab; only the startup
      // shortcut is lost.
    }
  }

  /** Signs out locally: drops the in-memory token and the session hint. */
  clear(): void {
    this.token.set(null);

    /*
     * THE HINT GOES, NOT A TOKEN — there is none here to remove. The cookie
     * itself is cleared by the server on /logout, which is the only thing that
     * can: it is HttpOnly, so this code cannot touch it.
     */
    try {
      localStorage.removeItem(SESSION_HINT_KEY);
    } catch {
      // Private mode. Nothing was stored, so nothing needs removing.
    }
  }
}
