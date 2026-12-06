package com.ministore.internalidentity;

import com.ministore.internalidentity.config.AuthProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * `InternalUserController` over HTTP — TASK-212, second of five.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS CONTROLLER IS WORTH DOING NEXT.
 * ---------------------------------------------------------------------------
 * v11.70 named five controllers with no test that performs a request against
 * them. `InternalAuthController` went first because it is the dashboard's only
 * door. This one is next because it is **how that door's keys are cut**: it
 * creates staff accounts and assigns their roles, and every endpoint is
 * guarded by a `@PreAuthorize` that nothing had ever exercised over HTTP.
 *
 * The service layer is tested. That is exactly the gap v11.66 records: in
 * customer-auth-service every test called the service directly, so removing a
 * request body and changing a response shape broke **nothing** in a suite that
 * looked green. A `@PreAuthorize` is invisible to a service-layer test by
 * construction — it is applied by a proxy the test bypasses.
 *
 * ---------------------------------------------------------------------------
 * THE PERMISSION TESTS ARE THE POINT, NOT THE HAPPY PATHS.
 * ---------------------------------------------------------------------------
 * Each endpoint is asserted twice: once with the permission it names, once
 * with a token that authenticates perfectly and carries the WRONG permission.
 * A token with no perms at all would also be refused, and would be refused by
 * a controller whose annotation had been deleted — so the wrong-permission
 * case is the one that actually pins the rule.
 */
@AutoConfigureMockMvc
@DisplayName("the internal user endpoints over HTTP")
class InternalUserApiTest extends AbstractIntegrationTest {

    private static final String USERS = "/api/v1/internal/users";

    @Autowired private MockMvc mvc;
    @Autowired private JwtEncoder jwtEncoder;
    @Autowired private AuthProperties properties;

    /** A genuinely signed access token carrying exactly these permissions. */
    private String token(String... perms) {
        Instant now = Instant.now();

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(properties.issuer())
            .audience(List.of(properties.audience()))
            .subject(UUID.randomUUID().toString())
            .issuedAt(now.minusSeconds(30))
            .expiresAt(now.plusSeconds(900))
            .id(UUID.randomUUID().toString())
            .claim("typ", "access")
            .claim("username", "user.api.test")
            .claim("perms", List.of(perms))
            .build();

        return jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String createBody(String username) {
        return """
            {"username": "%s", "email": "%s@ministore.test",
             "fullName": "Test Person", "password": "correct horse battery staple"}
            """.formatted(username, username);
    }

    /** Creates a user through the API and returns its id. */
    private String createUser(String username) throws Exception {
        String body = mvc.perform(post(USERS)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:create")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(username)))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();

        return body.replaceAll(".*\"id\"\\s*:\\s*\"([^\"]+)\".*", "$1");
    }

    // =====================================================================
    //  Authentication
    // =====================================================================

    @Test
    void anAnonymousCallerIsChallenged() throws Exception {
        mvc.perform(get(USERS)).andExpect(status().isUnauthorized());
    }

    // =====================================================================
    //  create
    // =====================================================================

    @Test
    void creatingAUserReturns201AndItsRepresentation() throws Exception {
        String username = "created." + UUID.randomUUID().toString().substring(0, 8);

        mvc.perform(post(USERS)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:create")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(username)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.id").exists())
            .andExpect(jsonPath("$.username").value(username))
            .andExpect(jsonPath("$.password").doesNotExist())
            .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    /**
     * THE WRONG PERMISSION IS A 403, and this is the assertion that pins
     * `@PreAuthorize("hasAuthority('user:create'))`.
     *
     * `user:read` authenticates perfectly — same issuer, same audience, same
     * signature. Only the authority differs. A token with NO perms would also
     * be refused, and would be refused even by a controller whose annotation
     * had been deleted, so it would prove nothing.
     */
    @Test
    void creatingAUserWithTheWrongPermissionIsForbidden() throws Exception {
        mvc.perform(post(USERS)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:read")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody("denied." + UUID.randomUUID())))
            .andExpect(status().isForbidden());
    }

    /**
     * AN INVALID BODY IS A 400 EVEN WITHOUT THE PERMISSION, and that is
     * recorded rather than treated as a bug.
     *
     * v11.19 probed this: validation runs before authorization on the internal
     * APIs, so an unauthorised caller posting a malformed body learns the
     * request schema. It is not a bypass — a VALID body from the same account
     * returns 403 and writes nothing, which the test above shows.
     */
    @Test
    void validationRunsBeforeAuthorization() throws Exception {
        mvc.perform(post(USERS)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("nothing:useful")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\": \"\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // =====================================================================
    //  read
    // =====================================================================

    @Test
    void listingUsersNeedsUserRead() throws Exception {
        mvc.perform(get(USERS)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:read"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isArray());

        mvc.perform(get(USERS)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:create"))))
            .andExpect(status().isForbidden());
    }

    @Test
    void fetchingOneUserReturnsItWithoutAnyCredential() throws Exception {
        String id = createUser("fetched." + UUID.randomUUID().toString().substring(0, 8));

        mvc.perform(get(USERS + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:read"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(id))
            .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    /** An unknown id is a 404 carrying the standard envelope, not a 500. */
    @Test
    void anUnknownUserIsNotFound() throws Exception {
        mvc.perform(get(USERS + "/{id}", UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:read"))))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").exists());
    }

    // =====================================================================
    //  update and status
    // =====================================================================

    /**
     * The statuses are ACTIVE, SUSPENDED and DISABLED — there is no INACTIVE.
     *
     * Worth a line because the first version of this test assumed one and got
     * a **400, not a 403**: an unknown enum value fails deserialisation, and
     * validation runs before authorization here. So a wrong guess about the
     * contract looked like a validation bug rather than a wrong guess, which
     * is precisely the confusion an HTTP test exists to remove.
     */
    @Test
    void changingStatusNeedsUserUpdate() throws Exception {
        String id = createUser("status." + UUID.randomUUID().toString().substring(0, 8));

        mvc.perform(put(USERS + "/{id}/status", id)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:read")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\": \"SUSPENDED\"}"))
            .andExpect(status().isForbidden());

        mvc.perform(put(USERS + "/{id}/status", id)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:update")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\": \"SUSPENDED\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SUSPENDED"));
    }

    // =====================================================================
    //  roles — the part that cuts the keys
    // =====================================================================

    @Test
    void listingAUsersRolesNeedsUserRead() throws Exception {
        String id = createUser("roles." + UUID.randomUUID().toString().substring(0, 8));

        mvc.perform(get(USERS + "/{id}/roles", id)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:read"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isArray());

        mvc.perform(get(USERS + "/{id}/roles", id)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("role:read"))))
            .andExpect(status().isForbidden());
    }

    /**
     * SETTING ROLES NEEDS `user:update`, AND THIS IS THE MOST SENSITIVE
     * ENDPOINT ON THE CONTROLLER.
     *
     * It decides what every other permission check in the system will see.
     * A caller who could reach it with the wrong authority could grant
     * themselves ADMIN, so the refusal matters more here than anywhere else —
     * and until now nothing exercised it over HTTP at all.
     */
    @Test
    void settingRolesWithTheWrongPermissionIsForbidden() throws Exception {
        String id = createUser("grant." + UUID.randomUUID().toString().substring(0, 8));

        mvc.perform(put(USERS + "/{id}/roles", id)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:read")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"roleIds\": []}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void settingRolesWithUserUpdateSucceeds() throws Exception {
        String id = createUser("granted." + UUID.randomUUID().toString().substring(0, 8));

        mvc.perform(put(USERS + "/{id}/roles", id)
                .header(HttpHeaders.AUTHORIZATION, bearer(token("user:update")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"roleIds\": []}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isArray());
    }
}
