package com.ministore.notification;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * TASK-110's expected result, asserted: "service starts and reports healthy".
 *
 * NO CONTAINERS, because there is nothing to containerise — this service owns
 * no datastore until TASK-111 chooses one and no broker until TASK-113. A
 * Testcontainers dependency here would make the build need Docker to prove a
 * context loads.
 *
 * THE DENY-BY-DEFAULT HALF IS THE PART WORTH HAVING. "Starts and reports
 * healthy" is satisfied by one request; the assertion that costs nothing now
 * and pays later is that everything ELSE is refused, because TASK-115 adds
 * customer-scoped notification reads and an endpoint left open would expose one
 * customer's history to anyone with a URL. If someone later relaxes
 * SecurityConfig to permitAll while wiring that API, this fails.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("the notification-service skeleton")
class NotificationSkeletonTest {
    /**
     * TASK-115 wired a resource server, so `customerJwtDecoder` must build
     * before this context starts - even for a class that makes no HTTP
     * request. Without the key every test in the module fails at bean
     * creation, naming neither the yaml nor the property (v11.77).
     */
    @DynamicPropertySource
    static void customerToken(DynamicPropertyRegistry registry) {
        CustomerTokenFixture.register(registry);
    }


    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("starts: the context loads with no datastore and no broker")
    void contextLoads() {
        assertThat(context).isNotNull();
        assertThat(context.getEnvironment().getProperty("spring.application.name"))
            .isEqualTo("notification-service");
    }

    /**
     * HEALTH BECAME MEANINGFUL WHEN TASK-112 ADDED THE DATASTORE, and this test
     * records the change rather than working around it.
     *
     * Under TASK-110 this asserted 200/UP, because nothing could be down. The
     * Mongo driver contributes a health indicator, and this module's test
     * configuration points at `localhost:1` on purpose — so health is now
     * genuinely DOWN and the endpoint answers 503.
     *
     * THAT IS WORTH ASSERTING RATHER THAN SUPPRESSING. `start-all.sh` waits for
     * `/actuator/health` to return 200 before calling a service ready, so a
     * wrong `NOTIFICATION_MONGO_URI` in `infra/.env` now surfaces as a service
     * the launcher reports as failed — instead of one that starts, looks fine,
     * and throws at the first write. Disabling the contributor in the test
     * config would have made this test pass and thrown that away.
     *
     * The UP case needs a real server and is asserted in
     * NotificationDocumentTest, which has one.
     */
    @Test
    @DisplayName("answers health, and reports DOWN because this config's Mongo is unreachable")
    void reportsUnhealthyWithoutItsDatastore() throws Exception {
        mockMvc.perform(get("/actuator/health"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.status").value("DOWN"))
            /*
             * NAMED, so the reason is visible. `show-details: always` is what
             * makes a 503 diagnosable rather than mysterious — without the
             * component name, "DOWN" says a service is broken without saying
             * which dependency.
             */
            .andExpect(jsonPath("$.components.mongo.status").value("DOWN"));
    }

    @Test
    @DisplayName("refuses every other path with 401 — TASK-115 wired the mechanism")
    void everythingElseIsRefused() throws Exception {
        /*
         * 401 SINCE TASK-115, AND THIS TEST PREDICTED THE CHANGE.
         *
         * It used to assert 403 and said why: a 401 is a CHALLENGE, issued by
         * an `AuthenticationEntryPoint`, and an entry point is contributed by
         * a MECHANISM - `oauth2ResourceServer`, `httpBasic`, `formLogin`. The
         * skeleton configured none, so Spring Security fell back to
         * `Http403ForbiddenEntryPoint` and answered 403: there was no scheme
         * it could name in a `WWW-Authenticate` header, so it did not pretend
         * there was one.
         *
         * Its own comment then named this moment: "when TASK-115 adds the
         * customer resource server, these same requests START answering 401
         * - so this test failing is the signal that the mechanism arrived,
         * and the fix then is to update these expectations deliberately
         * rather than to discover the change later."
         *
         * It arrived, the test failed, and this is that deliberate update.
         * The 401 now carries a `WWW-Authenticate` header - with no
         * `resource_metadata`, because `BearerChallenge` strips the internal
         * URL Spring Security 7 would otherwise disclose (v11.63).
         */
        mockMvc.perform(get("/api/v1/me/notifications")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("the refusal carries no body, so it leaks nothing about what exists")
    void refusalSaysNothing() throws Exception {
        /*
         * A prober must not be able to map this service. An empty body means
         * `/api/v1/me/notifications` and `/nonsense` are indistinguishable -
         * the same refusal-to-confirm property TASK-130 relied on for a
         * foreign order.
         *
         * STILL TRUE AT 401, which is worth re-checking rather than assuming:
         * Spring Security 7 appends `resource_metadata` to the
         * `WWW-Authenticate` header naming this service's own URL, and
         * `BearerChallenge` is what removes it (v11.63). Without that, the
         * refusal would leak the internal topology even with a zero-byte
         * body.
         */
        String declared = mockMvc.perform(get("/api/v1/me/notifications"))
            .andExpect(status().isUnauthorized())
            .andReturn().getResponse().getContentAsString();
        String nonsense = mockMvc.perform(get("/nonsense"))
            .andExpect(status().isUnauthorized())
            .andReturn().getResponse().getContentAsString();

        assertThat(declared).isEmpty();
        assertThat(nonsense).isEqualTo(declared);
    }

    @Test
    @DisplayName("exposes health and info, and nothing else from actuator")
    void exposesOnlyHealthAndInfo() throws Exception {
        mockMvc.perform(get("/actuator/info")).andExpect(status().isOk());
        /*
         * TASK-034's project-wide default is `include: health,info`. An
         * unexposed endpoint is 404 rather than 401 — it is permitted by
         * SecurityConfig and simply not registered — so this asserts the
         * EXPOSURE list rather than the security rule, and would fail if
         * someone widened it to `*` and put env or configprops on an open path.
         */
        mockMvc.perform(get("/actuator/env")).andExpect(status().isNotFound());
        mockMvc.perform(get("/actuator/beans")).andExpect(status().isNotFound());
    }
}
