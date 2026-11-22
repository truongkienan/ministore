import { Injectable, computed, signal } from '@angular/core';

/* =============================================================================
   THE SPLIT IS THE POINT OF THIS FILE — TASK-122.
   =============================================================================

   docs/authentication.md line 124 specifies the client's storage: "The access
   token is held in memory only — never `localStorage`, which is readable by
   any injected script. The refresh token is an `HttpOnly; Secure;
   SameSite=Strict` cookie, unreadable by JavaScript entirely."

   THE FIRST HALF IS HONOURED HERE. THE SECOND CANNOT BE, and that is a backend
   fact rather than a shortcut taken here: CustomerAuthController returns the
   refresh token in the JSON body of /login, and POST /refresh reads it from
   the REQUEST BODY. Nothing in customer-auth-service issues a cookie — no
   ResponseCookie, no Set-Cookie, no HttpOnly anywhere in the service. Moving
   to a cookie means changing that service plus CORS credentials handling,
   which is backend work inside a frontend phase. The dashboard's
   session.store.ts records hitting exactly this wall for the internal domain.

   SO WHY localStorage AND NOT THE DASHBOARD'S sessionStorage, which would have
   been the consistent choice. The customer refresh token lives THIRTY DAYS
   where the internal one lives twelve hours, and the documented reason is
   "shoppers should not re-enter a password weekly". sessionStorage dies with
   the tab, so copying the dashboard would have quietly reduced a deliberate
   30-day design to one tab session — a product regression hidden inside a
   technical choice, and invisible in every test that runs inside one session.

   WHAT THIS COSTS, STATED PLAINLY RATHER THAN PRESENTED AS COMPLIANCE: an
   injected script on this origin can read the refresh token and hold 30 days
   of access. The access token is unreachable, which is what the document
   explicitly asked for and why it asked. This is a recorded deviation from
   docs/authentication.md, not an implementation of it.

   THE KEY IS THE ONE THE DASHBOARD RESERVED. TASK-138 chose
   `ministore.client.session` for this app and asserted the dashboard never
   writes it, so the pair was picked once by someone looking at both. In
   development the two apps sit on different ports and therefore different
   origins, so any key would pass; it matters in production, where NGINX serves
   both from one hostname and therefore one store.
   ============================================================================= */
const REFRESH_KEY = 'ministore.client.session';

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
   * Stored as JSON rather than as a bare string so it can gain fields without
   * a migration, and parsed defensively: a value that is present but malformed
   * is treated as signed out rather than thrown, because the alternative is an
   * application that cannot start until the shopper clears their own browser
   * storage.
   */
  readRefreshToken(): string | null {
    const raw = localStorage.getItem(REFRESH_KEY);
    if (raw === null) {
      return null;
    }

    try {
      const parsed = JSON.parse(raw) as { refreshToken?: unknown };
      return typeof parsed.refreshToken === 'string' && parsed.refreshToken.length > 0
        ? parsed.refreshToken
        : null;
    } catch {
      return null;
    }
  }

  writeRefreshToken(refreshToken: string): void {
    localStorage.setItem(REFRESH_KEY, JSON.stringify({ refreshToken }));
  }

  /** Signs out locally: drops the in-memory token and the stored one. */
  clear(): void {
    this.token.set(null);
    localStorage.removeItem(REFRESH_KEY);
  }
}
