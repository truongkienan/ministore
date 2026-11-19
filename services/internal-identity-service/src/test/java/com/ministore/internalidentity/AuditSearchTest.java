package com.ministore.internalidentity;

import com.ministore.internalidentity.config.AuthProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The audit log search — TASK-145, and the FIRST TEST THIS ENDPOINT HAS EVER
 * HAD.
 *
 * `GET /api/v1/internal/audit-logs` has existed since TASK-049 and nothing
 * exercised it: `AuditEventConsumerTest` covers the Kafka listener that WRITES
 * rows, and `InternalSecurityTest` covers token validation against a different
 * path. So the filters were never checked against the query they compile to.
 *
 * TASK-145 ADDED THE `resourceType` FILTER. The task asks for "filters by
 * actor, action, target, and date range" and the target was the one not
 * implemented — the column has been NOT NULL since V1 and
 * `AuditLogResponse` already exposed it, so only the WHERE clause was missing.
 *
 * EVERY FILTER TEST ASSERTS WHAT IS EXCLUDED as well as what matches. A search
 * that ignored its parameters entirely would pass any test that only checked
 * the wanted row is present.
 */
@AutoConfigureMockMvc
class AuditSearchTest extends AbstractIntegrationTest {

    private static final String AUDIT = "/api/v1/internal/audit-logs";

    @Autowired
    MockMvc mvc;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    AuthProperties properties;

    @BeforeEach
    void seedRows() {
        // The container is shared across classes, so another class's rows would
        // otherwise be counted here.
        jdbc.update("DELETE FROM audit_logs");

        insert("alice", "ROLE_CREATED", "Role", "r-1", Instant.now().minus(3, ChronoUnit.DAYS));
        insert("alice", "USER_SUSPENDED", "InternalUser", "u-1", Instant.now().minus(2, ChronoUnit.DAYS));
        insert("bob", "ROLE_CREATED", "Role", "r-2", Instant.now().minus(1, ChronoUnit.DAYS));
    }

    /** Unfiltered, newest first — which is how a log is read. */
    @Test
    void returnsEveryEntryNewestFirst() throws Exception {
        mvc.perform(get(AUDIT).header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalItems").value(3))
            .andExpect(jsonPath("$.items.length()").value(3))
            .andExpect(jsonPath("$.items[0].actorUsername").value("bob"))
            .andExpect(jsonPath("$.items[2].actorUsername").value("alice"));
    }

    @Test
    void filtersByActor() throws Exception {
        mvc.perform(get(AUDIT).param("actor", "alice")
                .header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalItems").value(2))
            .andExpect(jsonPath("$.items[?(@.actorUsername == 'bob')]").isEmpty());
    }

    @Test
    void filtersByAction() throws Exception {
        mvc.perform(get(AUDIT).param("action", "ROLE_CREATED")
                .header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalItems").value(2))
            .andExpect(jsonPath("$.items[?(@.action == 'USER_SUSPENDED')]").isEmpty());
    }

    /** THE FILTER TASK-145 ADDED — the "target" the task names. */
    @Test
    void filtersByTarget() throws Exception {
        mvc.perform(get(AUDIT).param("resourceType", "InternalUser")
                .header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalItems").value(1))
            .andExpect(jsonPath("$.items[0].resourceType").value("InternalUser"))
            .andExpect(jsonPath("$.items[0].resourceId").value("u-1"))
            .andExpect(jsonPath("$.items[?(@.resourceType == 'Role')]").isEmpty());
    }

    /** The four combine, rather than the last one winning. */
    @Test
    void combinesTheFilters() throws Exception {
        mvc.perform(get(AUDIT)
                .param("actor", "alice")
                .param("resourceType", "Role")
                .header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalItems").value(1))
            .andExpect(jsonPath("$.items[0].resourceId").value("r-1"));
    }

    @Test
    void filtersByDateRange() throws Exception {
        String from = Instant.now().minus(36, ChronoUnit.HOURS).toString();

        mvc.perform(get(AUDIT).param("from", from)
                .header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            // Only bob's, a day ago; alice's are two and three days back.
            .andExpect(jsonPath("$.totalItems").value(1))
            .andExpect(jsonPath("$.items[0].actorUsername").value("bob"));
    }

    @Test
    void filtersByAnUpperDateBound() throws Exception {
        String to = Instant.now().minus(36, ChronoUnit.HOURS).toString();

        mvc.perform(get(AUDIT).param("to", to)
                .header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalItems").value(2))
            .andExpect(jsonPath("$.items[?(@.actorUsername == 'bob')]").isEmpty());
    }

    /**
     * A blank parameter must behave as absent.
     *
     * The service's blankToNull is what makes this work, and it matters because
     * a form that submits every field sends empty strings for the ones nobody
     * filled in — which would otherwise match no rows at all.
     */
    @Test
    void treatsBlankFiltersAsAbsent() throws Exception {
        mvc.perform(get(AUDIT)
                .param("actor", "")
                .param("action", "  ")
                .param("resourceType", "")
                .header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalItems").value(3));
    }

    @Test
    void pagesTheResults() throws Exception {
        mvc.perform(get(AUDIT).param("size", "2")
                .header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.totalItems").value(3))
            .andExpect(jsonPath("$.totalPages").value(2))
            .andExpect(jsonPath("$.page").value(0));
    }

    /** No match is an empty page, not a 404: "nothing happened" is an answer. */
    @Test
    void returnsAnEmptyPageWhenNothingMatches() throws Exception {
        mvc.perform(get(AUDIT).param("actor", "nobody")
                .header("Authorization", "Bearer " + token("audit:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalItems").value(0))
            .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void refusesACallerWithoutAuditRead() throws Exception {
        mvc.perform(get(AUDIT).header("Authorization", "Bearer " + token("user:read")))
            .andExpect(status().isForbidden());
    }

    @Test
    void refusesAnUnauthenticatedCaller() throws Exception {
        mvc.perform(get(AUDIT)).andExpect(status().isUnauthorized());
    }

    private void insert(String actor, String action, String resourceType, String resourceId,
                        Instant at) {
        jdbc.update("""
            INSERT INTO audit_logs
                (id, actor_id, actor_username, action, resource_type, resource_id, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """,
            UUID.randomUUID(), UUID.randomUUID(), actor, action, resourceType, resourceId,
            java.sql.Timestamp.from(at));
    }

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
            .claim("username", "audit.test")
            .claim("perms", List.of(perms))
            .build();

        return jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }
}
