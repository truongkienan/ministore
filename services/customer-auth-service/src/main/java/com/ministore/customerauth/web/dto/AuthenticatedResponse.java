package com.ministore.customerauth.web.dto;

/**
 * What a successful login or refresh returns to the browser — TASK-209.
 *
 * **THE REFRESH TOKEN IS DELIBERATELY ABSENT.** It travels in an `HttpOnly`
 * cookie instead, and `docs/authentication.md` has specified that since Phase 4.
 * Leaving the field here as well — even "for convenience", even "just for the
 * mobile client we might build" — would defeat the entire change: an injected
 * script reads the response body as easily as it read `localStorage`, so a
 * fallback is not a fallback, it is the vulnerability with extra steps.
 *
 * `LoginResponse` still carries it, because the SERVICE layer has to hand the
 * token to the controller somehow. The controller is where it stops.
 *
 * The access token stays in the body on purpose: it is short-lived (15 minutes)
 * and the client holds it in memory, which `authentication.md` also specifies.
 * A cookie for the access token would be sent on every request to this origin
 * and would need CSRF protection to be safe; a bearer header does not.
 */
public record AuthenticatedResponse(
    String accessToken,
    String tokenType,
    long expiresIn
) {

    public static AuthenticatedResponse from(LoginResponse full) {
        return new AuthenticatedResponse(
            full.accessToken(), full.tokenType(), full.expiresIn());
    }
}
