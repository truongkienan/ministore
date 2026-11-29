package com.ministore.customerauth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockCookie;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import jakarta.servlet.http.Cookie;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The refresh token's cookie — TASK-209.
 *
 * ---------------------------------------------------------------------------
 * THIS IS customer-auth-service's FIRST WEB-LAYER TEST, AND THAT IS THE
 * FINDING THAT MATTERS MOST HERE.
 * ---------------------------------------------------------------------------
 * `CustomerAuthBehaviourTest` is ten good tests that all call the SERVICE
 * directly — `refreshes.refresh(...)`, a `login(...)` helper. None of them goes
 * through HTTP. So the controller's contract has never been verified: the
 * response shape, the status codes, what the endpoints read from the request.
 *
 * It showed. Changing `/login` to omit the refresh token from its body and
 * `/refresh` to take no body at all broke **nothing** in that suite — a change
 * that would have stopped the client app working outright passed on the first
 * run. A green suite said the contract was intact while the contract had
 * changed completely.
 *
 * So these tests are not only about the cookie. They are the first thing
 * standing between this service's HTTP surface and a silent break.
 */
@AutoConfigureMockMvc
class RefreshCookieTest extends AbstractIntegrationTest {

    private static final String AUTH = "/api/v1/auth/customers";
    private static final String COOKIE = "ministore_refresh";
    private static final String PASSWORD = "Str0ng-Passw0rd!";

    @Autowired private MockMvc mvc;

    /** Registers and logs in, returning the login response's cookie. */
    private Cookie signIn(String email) throws Exception {
        mvc.perform(post(AUTH + "/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD
                    + "\",\"fullName\":\"Cookie Probe\"}"))
            .andExpect(status().isCreated());

        MvcResult result = mvc.perform(post(AUTH + "/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isOk())
            .andReturn();

        Cookie cookie = result.getResponse().getCookie(COOKIE);
        assertThat(cookie).as("login must set the refresh cookie").isNotNull();
        return cookie;
    }

    // ===================================================================
    //  The cookie's attributes — each one is load-bearing
    // ===================================================================

    /**
     * `HttpOnly` IS THE ENTIRE POINT, and the rest of the attributes are what
     * make it safe to rely on. Asserted individually rather than against a
     * formatted header string, so a failure names which attribute went missing.
     */
    @Test
    void theRefreshCookieIsHttpOnlySecureAndStrictlySameSite() throws Exception {
        Cookie cookie = signIn("attributes@example.com");

        assertThat(cookie.isHttpOnly())
            .as("httpOnly is what makes the token unreadable by an injected script, "
                + "which localStorage never was")
            .isTrue();
        assertThat(cookie.getSecure()).isTrue();
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Strict");

        /*
         * THE NARROW PATH. A cookie scoped to "/" would be attached to every
         * request to this origin, including all eleven services' endpoints,
         * none of which have any use for a 30-day credential.
         *
         * It must also match the gateway's public prefix exactly — if the
         * gateway ever rewrites the path before proxying, the cookie stops
         * being sent and refresh fails silently for everyone.
         */
        assertThat(cookie.getPath()).isEqualTo(AUTH);
        assertThat(cookie.getMaxAge()).isEqualTo((int) java.time.Duration.ofDays(30).getSeconds());
    }

    /**
     * AND THE BODY NO LONGER CARRIES IT — the assertion that makes the change
     * worth making.
     *
     * Leaving the field in as well, for any reason, would defeat the whole
     * thing: an injected script reads a response body as easily as it read
     * `localStorage`, so a fallback is the vulnerability with extra steps.
     */
    @Test
    void theLoginBodyDoesNotCarryTheRefreshToken() throws Exception {
        mvc.perform(post(AUTH + "/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"body@example.com\",\"password\":\"" + PASSWORD
                    + "\",\"fullName\":\"Cookie Probe\"}"))
            .andExpect(status().isCreated());

        mvc.perform(post(AUTH + "/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"body@example.com\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.refreshToken").doesNotExist())
            // The access token still does, and must: it is short-lived and the
            // client holds it in memory, which authentication.md specifies.
            .andExpect(jsonPath("$.accessToken").exists())
            .andExpect(jsonPath("$.expiresIn").exists());
    }

    // ===================================================================
    //  Refresh
    // ===================================================================

    @Test
    void refreshReadsTheCookieAndNeedsNoBody() throws Exception {
        Cookie cookie = signIn("refresh@example.com");

        mvc.perform(post(AUTH + "/refresh").cookie(cookie))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accessToken").exists())
            .andExpect(jsonPath("$.refreshToken").doesNotExist());
    }

    /**
     * THE COOKIE IS RE-ISSUED, because the server ROTATES the token on every
     * refresh.
     *
     * Without this the browser keeps sending the old one, which the rotation
     * has just invalidated — so the FIRST refresh works and the second fails.
     * The symptom is a session that lasts exactly one refresh interval, which
     * reads as a 15-minute token rather than as a bug.
     */
    @Test
    void refreshReissuesTheCookieBecauseTheTokenRotates() throws Exception {
        Cookie first = signIn("rotate@example.com");

        MvcResult refreshed = mvc.perform(post(AUTH + "/refresh").cookie(first))
            .andExpect(status().isOk())
            .andReturn();

        Cookie second = refreshed.getResponse().getCookie(COOKIE);
        assertThat(second).as("refresh must set a new cookie").isNotNull();
        assertThat(second.getValue())
            .as("the token rotates, so the cookie must carry the NEW one")
            .isNotBlank()
            .isNotEqualTo(first.getValue());

        /* And the new one works, which is what proves the rotation was followed. */
        mvc.perform(post(AUTH + "/refresh").cookie(second))
            .andExpect(status().isOk());
    }

    /**
     * A MISSING COOKIE IS A 401, NOT A 400.
     *
     * `@CookieValue` without `required = false` throws
     * `MissingRequestCookieException` — a 400, which tells a client "your
     * request was malformed" when the truth is "you are not signed in". The
     * client's refresh interceptor acts on 401 and ignores 400, so getting this
     * wrong leaves a signed-out shopper with no error and no redirect.
     */
    @Test
    void refreshWithoutTheCookieIsUnauthorisedRatherThanABadRequest() throws Exception {
        mvc.perform(post(AUTH + "/refresh"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    /**
     * A BLANK COOKIE TAKES THE SAME BRANCH, AND THE CODE IS WHAT PROVES IT.
     *
     * A break probe caught this: removing `isBlank()` from the guard left only
     * the null check, and the test still passed on status alone — because an
     * empty token reaches `TokenRefreshService`, is not found, and throws
     * `InvalidRefreshTokenException`, which is ALSO a 401. Identical status,
     * different cause.
     *
     * So the code is asserted. `AUTHENTICATION_REQUIRED` means "you presented
     * nothing"; `INVALID_REFRESH_TOKEN` means "what you presented is not
     * valid", and conflating them costs a pointless hash and database lookup on
     * every blank cookie — plus the honesty of the answer. The sixth redundant
     * guard this project has probed; unlike the other five, this one is worth
     * keeping, so the test was sharpened rather than the guard removed.
     */
    @Test
    void refreshWithABlankCookieIsRefusedForPresentingNothing() throws Exception {
        mvc.perform(post(AUTH + "/refresh").cookie(new MockCookie(COOKIE, "")))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    /** And a cookie carrying a real-looking but unknown token is the OTHER code. */
    @Test
    void refreshWithAnUnknownTokenIsRefusedAsInvalid() throws Exception {
        mvc.perform(post(AUTH + "/refresh").cookie(new MockCookie(COOKIE, "not-a-real-token")))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
    }

    // ===================================================================
    //  Logout
    // ===================================================================

    /**
     * BOTH HALVES, and each is useless alone: revoking without clearing leaves
     * the browser presenting a dead token on every page load, and clearing
     * without revoking leaves a valid 30-day credential in the database for
     * anyone who captured it.
     */
    @Test
    void logoutClearsTheCookieAndRevokesTheToken() throws Exception {
        Cookie cookie = signIn("logout@example.com");

        MvcResult result = mvc.perform(post(AUTH + "/logout").cookie(cookie))
            .andExpect(status().isNoContent())
            .andReturn();

        Cookie cleared = result.getResponse().getCookie(COOKIE);
        assertThat(cleared).as("logout must send a deletion cookie").isNotNull();
        assertThat(cleared.getMaxAge()).isZero();
        assertThat(cleared.getValue()).isEmpty();

        /*
         * THE DELETION MUST MATCH ON PATH or the browser leaves the original in
         * place — logout appears to work, the server revokes the token, and the
         * browser keeps presenting it until it expires.
         */
        assertThat(cleared.getPath()).isEqualTo(cookie.getPath());

        /* And the token itself is dead, which is the half a cookie cannot do. */
        mvc.perform(post(AUTH + "/refresh").cookie(cookie))
            .andExpect(status().isUnauthorized());
    }

    /**
     * LOGGING OUT WHEN ALREADY LOGGED OUT IS A SUCCESS, not an error. The old
     * signature required the token in a body, so a client that had lost it
     * could not even ask.
     */
    @Test
    void logoutWithoutACookieSucceeds() throws Exception {
        mvc.perform(post(AUTH + "/logout"))
            .andExpect(status().isNoContent());
    }
}
