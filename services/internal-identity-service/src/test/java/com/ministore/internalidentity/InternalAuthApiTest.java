package com.ministore.internalidentity;

import com.ministore.internalidentity.service.InternalUserService;
import com.ministore.internalidentity.web.dto.CreateInternalUserRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Staff sign-in over HTTP — closes the first of v11.70's five KNOWN_GAPS.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS WAS THE ONE TO WRITE FIRST.
 * ---------------------------------------------------------------------------
 * `InternalAuthBehaviourTest` is ten good tests covering lockout, rotation,
 * replay, hashing and the forced password change — and every one of them calls
 * the SERVICE. `InternalAuthController` had no test that performed a request.
 *
 * That matters more here than anywhere else in this project: this is the
 * dashboard's only door. If the controller's contract breaks, nobody signs in,
 * and the suite says nothing — which is exactly what happened to
 * customer-auth-service under TASK-209, where removing `/refresh`'s request
 * body broke no test at all.
 *
 * WHAT THE SERVICE TESTS CANNOT SEE, and this does:
 *   - the response SHAPE, which is what the dashboard parses;
 *   - that a 401 is a 401 rather than a 500 carrying an exception;
 *   - that bean validation runs at all — `@Valid` on a record is invisible to a
 *     caller that constructs the record itself;
 *   - and the forced-password-change flow's two different response bodies,
 *     which differ only by a boolean the dashboard branches on.
 */
@AutoConfigureMockMvc
class InternalAuthApiTest extends AbstractIntegrationTest {

    private static final String AUTH = "/api/v1/auth/internal";
    private static final String PASSWORD = "correct-password-1";

    @Autowired private MockMvc mvc;
    @Autowired private InternalUserService users;

    /**
     * A fresh account, which ALWAYS requires a password change on first login.
     *
     * `InternalUser`'s administrator constructor sets `must_change_password`
     * unconditionally, so this is every internal user's first sign-in and not a
     * fresh-database edge case — the dashboard funnels all of them through its
     * change-password screen.
     */
    private void create(String username) {
        users.create(new CreateInternalUserRequest(
            username, username + "@example.invalid", "Test User", PASSWORD));
    }

    private String loginBody(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    // ===================================================================
    //  Login
    // ===================================================================

    /**
     * THE FIRST LOGIN RETURNS A SCOPED CHANGE TOKEN, NOT A SESSION, and the
     * dashboard branches on `mustChangePassword` to know that.
     *
     * The flag is the whole contract here: a client that ignored it would store
     * a five-minute token carrying no `roles` and no `perms` as if it were a
     * session, and every dashboard request would 403 — authenticated, without
     * authority.
     */
    @Test
    void aFirstLoginRequiresAPasswordChangeAndSaysSo() throws Exception {
        create("first.login");

        mvc.perform(post(AUTH + "/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(loginBody("first.login", PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.mustChangePassword").value(true))
            .andExpect(jsonPath("$.accessToken").exists())
            // No refresh token with a change token: there is no session to
            // resume until the password is replaced.
            .andExpect(jsonPath("$.refreshToken").doesNotExist());
    }

    /**
     * A WRONG PASSWORD IS A 401 WITH A CODE, not a 500.
     *
     * `InternalLoginService` throws for a wrong password, a locked account and
     * an inactive one identically — so this also pins that the HTTP layer turns
     * that exception into an authentication failure rather than leaking it.
     */
    @Test
    void aWrongPasswordIsUnauthorised() throws Exception {
        create("wrong.password");

        mvc.perform(post(AUTH + "/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(loginBody("wrong.password", "not-the-password")))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    /** An unknown username fails identically — no account enumeration. */
    @Test
    void anUnknownUsernameFailsIdenticallyToAWrongPassword() throws Exception {
        mvc.perform(post(AUTH + "/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(loginBody("no.such.user", PASSWORD)))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    /**
     * BEAN VALIDATION RUNS, which no service test can show.
     *
     * `@Valid` on the request record is invisible to a caller that constructs
     * the record itself — only a request can prove the annotation is wired. A
     * blank username must be a 400 naming the field rather than reaching the
     * service and failing as a lookup.
     */
    @Test
    void aBlankUsernameIsRejectedByValidation() throws Exception {
        mvc.perform(post(AUTH + "/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(loginBody("", PASSWORD)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    /** Malformed JSON is a 400 from the envelope, not a stack trace. */
    @Test
    void malformedJsonIsABadRequest() throws Exception {
        mvc.perform(post(AUTH + "/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{not json"))
            .andExpect(status().isBadRequest());
    }

    // ===================================================================
    //  The password change, and the session it unlocks
    // ===================================================================

    /**
     * THE WHOLE FIRST-RUN FLOW OVER HTTP: login, change, log in again.
     *
     * This is the path every internal user takes once and the dashboard's only
     * way in. Asserted end to end because the three requests share state the
     * service tests set up directly — the change token authorises the change,
     * and only then does a login yield a refresh token.
     */
    @Test
    void changingThePasswordTurnsTheNextLoginIntoASession() throws Exception {
        create("full.flow");

        String changeToken = com.jayway.jsonpath.JsonPath.read(
            mvc.perform(post(AUTH + "/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(loginBody("full.flow", PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(),
            "$.accessToken");

        mvc.perform(post(AUTH + "/password")
                .header("Authorization", "Bearer " + changeToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + PASSWORD
                    + "\",\"newPassword\":\"replacement-pass-1\"}"))
            .andExpect(status().isNoContent());

        mvc.perform(post(AUTH + "/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(loginBody("full.flow", "replacement-pass-1")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.mustChangePassword").value(false))
            .andExpect(jsonPath("$.refreshToken").exists())
            .andExpect(jsonPath("$.tokenType").value("Bearer"));
    }

    /** No Authorization header at all: a 401, not a 500 on a null. */
    @Test
    void changingThePasswordWithNoTokenIsUnauthorised() throws Exception {
        mvc.perform(post(AUTH + "/password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"a\",\"newPassword\":\"replacement-pass-1\"}"))
            .andExpect(status().isUnauthorized());
    }

    // ===================================================================
    //  Refresh and logout
    // ===================================================================

    /**
     * AN UNKNOWN REFRESH TOKEN IS A 401 CARRYING THE ENVELOPE.
     *
     * v11.31 records that this backend returns two different 401s — Spring
     * Security's has a ZERO-BYTE body, while an application 401 from the auth
     * endpoints carries the full envelope. The dashboard's refresh path must act
     * on one and not the other, so which kind this is matters to a client and
     * only a request can show it.
     */
    @Test
    void anUnknownRefreshTokenIsUnauthorisedWithAnEnvelope() throws Exception {
        mvc.perform(post(AUTH + "/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"a-token-that-never-existed\"}"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").exists())
            .andExpect(jsonPath("$.message").exists());
    }

    /**
     * LOGGING OUT AN UNKNOWN TOKEN SUCCEEDS, deliberately.
     *
     * `InternalAuthBehaviourTest` asserts the service is silent for a token
     * that never existed; this pins that the HTTP layer agrees rather than
     * turning the silence into a 404. Logging out when already logged out is
     * not an error.
     */
    @Test
    void loggingOutAnUnknownTokenIsStillNoContent() throws Exception {
        mvc.perform(post(AUTH + "/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"a-token-that-never-existed\"}"))
            .andExpect(status().isNoContent());
    }
}
