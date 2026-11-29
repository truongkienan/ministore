package com.ministore.customerauth.web;

import org.springframework.http.ResponseCookie;

import java.time.Duration;

/**
 * The customer refresh token's cookie — TASK-209.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS EXISTS. THE DOCUMENT WAS RIGHT AND THE CODE WAS WRONG.
 * ---------------------------------------------------------------------------
 * `docs/authentication.md` line 124 has specified the refresh token as an
 * `HttpOnly; Secure; SameSite=Strict` cookie, "unreadable by JavaScript
 * entirely", since Phase 4. The implementation returned it in the JSON body and
 * read it back from the request body, so the client had nowhere to keep it but
 * `localStorage` — for its full 30-day life. v11.31 recorded the deviation and
 * its cost honestly: an injected script gets 30 days.
 *
 * ---------------------------------------------------------------------------
 * THE THREE OBJECTIONS TO THE COOKIE ALL FAIL, which is why this is buildable
 * rather than aspirational. v11.31 called the fix "a backend change and
 * unscheduled" — true, and not the same as establishing it was possible.
 *
 *   1. `SameSite=Strict` IS SENT. Same-site is registrable domain plus scheme
 *      and PORTS DO NOT PARTICIPATE, so `http://localhost:4200` to
 *      `http://localhost:8090` is cross-ORIGIN and SAME-SITE. Strict blocks
 *      cross-site requests, not these. Production is same-ORIGIN anyway:
 *      TASK-179 proxies the API paths, which is why the production
 *      `apiBaseUrl` is empty.
 *   2. `Secure` IS ACCEPTED ON PLAIN HTTP LOCALHOST. Browsers treat
 *      `http://localhost` as a trustworthy origin, so the attribute does not
 *      have to be dropped in development — which would have been the version
 *      that silently ships insecure.
 *   3. CORS ALREADY ALLOWS CREDENTIALS. api-gateway's `SecurityConfig` sets
 *      `setAllowCredentials(true)` with both app origins listed.
 *
 * ---------------------------------------------------------------------------
 * A NARROW PATH, which TASK-209 left to be decided here and recorded.
 * ---------------------------------------------------------------------------
 * `/api/v1/auth/customers` rather than `/`. The cookie is needed by exactly two
 * endpoints under that prefix, and a cookie scoped to `/` would be attached to
 * every request the browser makes to this origin — including all eleven
 * services' endpoints, none of which have any use for it. A 30-day credential
 * should travel to as few places as possible.
 *
 * The cost of the narrow path is that it must match the gateway's public prefix
 * exactly; if the gateway ever rewrites the path before proxying, the cookie
 * stops being sent and refresh fails silently for everyone. `AuthCookieTest`
 * asserts the Path attribute for that reason.
 */
final class RefreshCookie {

    static final String NAME = "ministore_refresh";

    /**
     * Matches the token's own lifetime.
     *
     * NOT shorter: a cookie that expires before the token leaves a valid
     * credential in the database with no way to present it, so the shopper is
     * signed out while the server still believes the session is live. NOT
     * longer either — the browser would keep sending a token the server has
     * already rejected, turning every page load into a failed refresh.
     */
    private static final Duration LIFETIME = Duration.ofDays(30);

    private static final String PATH = "/api/v1/auth/customers";

    private RefreshCookie() {
    }

    /** The cookie carrying a freshly issued token. */
    static ResponseCookie issue(String refreshToken) {
        return base(refreshToken).maxAge(LIFETIME).build();
    }

    /**
     * The cookie that REMOVES it, for logout.
     *
     * An empty value with `maxAge(0)`, and the other attributes IDENTICAL to
     * the issuing cookie — a browser matches a deletion by name, domain and
     * path, so a mismatch on `Path` leaves the original in place and the
     * shopper stays signed in. That is the failure mode worth a comment: logout
     * appears to work, the server revokes the token, and the browser keeps
     * presenting it until it expires.
     */
    static ResponseCookie expire() {
        return base("").maxAge(0).build();
    }

    private static ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(NAME, value)
            /*
             * httpOnly is the entire point: it is what makes the token
             * unreadable by an injected script, which `localStorage` never was.
             */
            .httpOnly(true)
            .secure(true)
            .sameSite("Strict")
            .path(PATH);
    }
}
