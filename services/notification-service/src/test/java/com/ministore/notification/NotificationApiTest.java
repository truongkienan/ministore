package com.ministore.notification;

import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationChannel;
import com.ministore.notification.domain.NotificationType;
import com.ministore.notification.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.mongodb.MongoDBContainer;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The shopper's notification endpoints over HTTP — TASK-115.
 *
 * ---------------------------------------------------------------------------
 * REAL SIGNED TOKENS, NOT `jwt()`.
 * ---------------------------------------------------------------------------
 * `SecurityMockMvcRequestPostProcessors.jwt()` installs an authentication
 * without going through the decoder, so it cannot show that the issuer and
 * audience are actually checked — and those are the only things separating
 * this service's two account domains at the cryptographic level.
 * `CustomerTokenFixture` signs with the same key pair `customerJwtDecoder`
 * verifies against, so a token with the wrong issuer can be produced and
 * asserted refused.
 *
 * ---------------------------------------------------------------------------
 * ISOLATION IS THE PROPERTY WORTH MOST HERE.
 * ---------------------------------------------------------------------------
 * Every endpoint is `/me/`, so there is no id to substitute — but "my list
 * contains only mine" still has to be true, and the only way to show it is to
 * put another customer's notifications in the same collection and check they
 * do not appear. Two customers are seeded in every relevant test for that
 * reason.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("the notification endpoints over HTTP")
class NotificationApiTest {

    private static final String BASE = "/api/v1/me/notifications";

    @ServiceConnection
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8");

    static {
        MONGO.start();
    }

    @DynamicPropertySource
    static void customerToken(DynamicPropertyRegistry registry) {
        CustomerTokenFixture.register(registry);
    }

    @Autowired private MockMvc mvc;
    @Autowired private NotificationRepository notifications;

    private final UUID me = UUID.randomUUID();
    private final UUID someoneElse = UUID.randomUUID();

    @BeforeEach
    void clear() {
        notifications.deleteAll();
    }

    private String bearer(UUID customer) {
        return "Bearer " + CustomerTokenFixture.tokenFor(customer);
    }

    private Notification seed(UUID customer, NotificationChannel channel, boolean read) {
        Notification n = new Notification(
            UUID.randomUUID(), customer, channel, NotificationType.ORDER_CREATED,
            null, Map.of("orderNumber", "MS-2026-0001"),
            "We have received order MS-2026-0001",
            "Order MS-2026-0001 has been received.",
            UUID.randomUUID(), Instant.now());

        if (read) {
            n.markRead(Instant.now());
        }
        return notifications.save(n);
    }

    // =====================================================================
    //  Authentication
    // =====================================================================

    @Test
    void anAnonymousCallerIsChallenged() throws Exception {
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
    }

    /**
     * A TOKEN FROM THE WRONG ISSUER IS REFUSED, which `jwt()` could not show.
     *
     * It is signed with the right key and is otherwise well-formed; only the
     * issuer differs. That is the check keeping a token minted elsewhere out.
     */
    @Test
    void aTokenFromAnotherIssuerIsRefused() throws Exception {
        String foreign = CustomerTokenFixture.tokenFor(
            me, "http://evil.example.com", CustomerTokenFixture.AUDIENCE);

        mvc.perform(get(BASE).header(HttpHeaders.AUTHORIZATION, "Bearer " + foreign))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void aTokenForAnotherAudienceIsRefused() throws Exception {
        String foreign = CustomerTokenFixture.tokenFor(
            me, CustomerTokenFixture.ISSUER, "ministore-dashboard");

        mvc.perform(get(BASE).header(HttpHeaders.AUTHORIZATION, "Bearer " + foreign))
            .andExpect(status().isUnauthorized());
    }

    // =====================================================================
    //  list
    // =====================================================================

    @Test
    void theListReturnsOnlyMyOwnNotifications() throws Exception {
        seed(me, NotificationChannel.IN_APP, false);
        seed(someoneElse, NotificationChannel.IN_APP, false);

        mvc.perform(get(BASE).header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content.length()").value(1))
            .andExpect(jsonPath("$.content[0].subject")
                .value("We have received order MS-2026-0001"));
    }

    /**
     * THE EMAIL ROW IS NOT IN THE LIST.
     *
     * TASK-114 made one event produce two documents, and the EMAIL one is a
     * delivery record rather than a message. Returning both would show every
     * notification twice, the duplicate carrying a PENDING or FAILED status
     * that means nothing to a shopper.
     */
    @Test
    void theListExcludesTheEmailDeliveryRecord() throws Exception {
        seed(me, NotificationChannel.IN_APP, false);
        seed(me, NotificationChannel.EMAIL, false);

        mvc.perform(get(BASE).header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1));
    }

    /**
     * THE RESPONSE CARRIES NO INTERNAL DETAIL.
     *
     * `sourceEventId` in particular would hand a browser this system's own
     * event identifiers for no benefit.
     */
    @Test
    void theResponseExposesNoOperationalFields() throws Exception {
        seed(me, NotificationChannel.IN_APP, false);

        mvc.perform(get(BASE).header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[0].sourceEventId").doesNotExist())
            .andExpect(jsonPath("$.content[0].payload").doesNotExist())
            .andExpect(jsonPath("$.content[0].attempts").doesNotExist())
            .andExpect(jsonPath("$.content[0].lastError").doesNotExist())
            .andExpect(jsonPath("$.content[0].customerId").doesNotExist());
    }

    /**
     * AN ABSURD PAGE SIZE IS CLAMPED, NOT REJECTED.
     *
     * A client asking for 10,000 is a forgotten default, not an attack, and a
     * 400 would break a page that works everywhere else. The ceiling is what
     * stops one request reading the whole collection.
     */
    @Test
    void anOversizedPageIsClamped() throws Exception {
        seed(me, NotificationChannel.IN_APP, false);

        mvc.perform(get(BASE).param("size", "10000")
                .header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.size").value(100));
    }

    // =====================================================================
    //  unread count
    // =====================================================================

    @Test
    void theUnreadCountIgnoresReadOnesAndOtherCustomers() throws Exception {
        seed(me, NotificationChannel.IN_APP, false);
        seed(me, NotificationChannel.IN_APP, false);
        seed(me, NotificationChannel.IN_APP, true);
        seed(someoneElse, NotificationChannel.IN_APP, false);

        mvc.perform(get(BASE + "/unread-count").header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unread").value(2));
    }

    /** And the email row never inflates the badge. */
    @Test
    void theUnreadCountExcludesEmailRows() throws Exception {
        seed(me, NotificationChannel.IN_APP, false);
        seed(me, NotificationChannel.EMAIL, false);

        mvc.perform(get(BASE + "/unread-count").header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unread").value(1));
    }

    // =====================================================================
    //  mark read
    // =====================================================================

    @Test
    void markingOneReadChangesItAndTheCount() throws Exception {
        Notification mine = seed(me, NotificationChannel.IN_APP, false);

        mvc.perform(put(BASE + "/{id}/read", mine.getId())
                .header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.marked").value(1));

        assertThat(notifications.findById(mine.getId()).orElseThrow().isRead()).isTrue();
    }

    /** Twice is a no-op, and the first timestamp is the one kept. */
    @Test
    void markingTheSameOneTwiceIsANoOp() throws Exception {
        Notification mine = seed(me, NotificationChannel.IN_APP, false);

        mvc.perform(put(BASE + "/{id}/read", mine.getId())
                .header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(jsonPath("$.marked").value(1));

        Instant first = notifications.findById(mine.getId()).orElseThrow().getReadAt();

        mvc.perform(put(BASE + "/{id}/read", mine.getId())
                .header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.marked").value(0));

        assertThat(notifications.findById(mine.getId()).orElseThrow().getReadAt())
            .as("the first read is the one that counts")
            .isEqualTo(first);
    }

    /**
     * ANOTHER CUSTOMER'S NOTIFICATION CANNOT BE MARKED, AND THE ANSWER IS THE
     * SAME AS "ALREADY READ".
     *
     * **This is the assertion that matters most in the class.** The endpoint
     * takes an id, so it is the one place a caller could reach somebody
     * else's data — and a 404 would confirm which ids exist. `marked: 0` is
     * what an unknown id, a foreign id and an already-read id all return.
     */
    @Test
    void markingAForeignNotificationChangesNothingAndSaysNothing() throws Exception {
        Notification theirs = seed(someoneElse, NotificationChannel.IN_APP, false);

        mvc.perform(put(BASE + "/{id}/read", theirs.getId())
                .header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.marked").value(0));

        assertThat(notifications.findById(theirs.getId()).orElseThrow().isRead())
            .as("a shopper must not be able to mark someone else's notification read")
            .isFalse();
    }

    @Test
    void anUnknownNotificationIsTheSameAnswer() throws Exception {
        mvc.perform(put(BASE + "/{id}/read", UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.marked").value(0));
    }

    // =====================================================================
    //  mark all read
    // =====================================================================

    @Test
    void markingAllReadClearsOnlyMyUnreadOnes() throws Exception {
        seed(me, NotificationChannel.IN_APP, false);
        seed(me, NotificationChannel.IN_APP, false);
        seed(me, NotificationChannel.IN_APP, true);
        Notification theirs = seed(someoneElse, NotificationChannel.IN_APP, false);

        mvc.perform(put(BASE + "/read").header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.marked")
                .value(2));

        mvc.perform(get(BASE + "/unread-count").header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(jsonPath("$.unread").value(0));

        assertThat(notifications.findById(theirs.getId()).orElseThrow().isRead())
            .as("another customer's unread count must be untouched")
            .isFalse();
    }

    /** Nothing to clear is 0, not an error — a UI calls this on an empty list. */
    @Test
    void markingAllReadWithNothingUnreadReturnsZero() throws Exception {
        mvc.perform(put(BASE + "/read").header(HttpHeaders.AUTHORIZATION, bearer(me)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.marked").value(0));
    }
}
