package com.ministore.notification;

import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationChannel;
import com.ministore.notification.domain.NotificationStatus;
import com.ministore.notification.domain.NotificationType;
import com.ministore.notification.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The notifications collection against a REAL MongoDB — TASK-112.
 *
 * A CONTAINER AND NOT AN EMBEDDED FAKE, because the single thing this
 * collection guarantees server-side is the unique index on `sourceEventId`, and
 * "a duplicate is rejected" is not a claim an in-memory stand-in can settle.
 * Every other service in this project tests against its real engine for the
 * same reason.
 *
 * WHAT THIS CANNOT PROVE, stated rather than implied. TASK-112's expected
 * result is "notifications persist and are queryable per customer, newest
 * first" — and the only writer is TASK-113's Kafka consumer, which is blocked
 * behind Q-007. So persistence and querying are proved here through the
 * repository, and the end-to-end path stays unproven until TASK-113. That is
 * the same two-halves treatment TASK-197's status records for its own expected
 * result.
 *
 * THE INDEXES ARE ASSERTED AGAINST THE SERVER, not against annotations. There
 * are no `@Indexed` annotations on the document on purpose — Spring Data's
 * `auto-index-creation` has defaulted to false since 3.0, so they would create
 * nothing — and `infra/mongo/init/01-create-user-and-indexes.js` owns the
 * definitions. A container started from the plain `mongo` image does NOT run
 * that script, so the test creates the same three indexes itself and then
 * asserts the behaviour they are there for. That is a real limitation: this
 * proves the indexes WORK, not that the init script creates them.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@DisplayName("the notifications collection")
class NotificationDocumentTest {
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


    /**
     * Pinned to the same major version as `infra/docker-compose.yml`'s
     * `mongo:8`. A test passing against a different engine version than
     * development runs is a result about the wrong thing.
     */
    @Container
    @ServiceConnection
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8");

    @Autowired
    private NotificationRepository notifications;

    @Autowired
    private MongoTemplate mongo;

    @Autowired
    private MockMvc mockMvc;

    private static final UUID ALICE = UUID.fromString("01a20c24-aaaa-7e05-b825-a998fd5f1341");
    private static final UUID BOB = UUID.fromString("01a20c24-bbbb-7e05-b825-a998fd5f1341");

    @BeforeEach
    void reset() {
        notifications.deleteAll();
        /*
         * The init script's three indexes, recreated here because a plain
         * `mongo:8` container never ran it. Written in the same order and shape
         * so a divergence between this and the script is visible side by side.
         */
        mongo.getCollection("notifications").createIndex(
            new org.bson.Document("customerId", 1).append("createdAt", -1));
        mongo.getCollection("notifications").createIndex(
            new org.bson.Document("status", 1).append("createdAt", 1));
        mongo.getCollection("notifications").createIndex(
            new org.bson.Document("sourceEventId", 1),
            new com.mongodb.client.model.IndexOptions().unique(true));
    }

    private Notification notification(UUID customer, NotificationType type,
                                      NotificationChannel channel, Instant createdAt,
                                      UUID sourceEventId) {
        return new Notification(
            UUID.randomUUID(), customer, channel, type,
            new Notification.Recipient("probe@example.com", "Probe Recipient"),
            Map.of("orderNumber", "MS-20261126-0001", "totalAmount", "251.0000"),
            "Your order is confirmed", "Thank you for your order.",
            sourceEventId, createdAt);
    }

    // =====================================================================
    // the expected result
    // =====================================================================

    @Test
    @DisplayName("persists a notification and reads it back whole")
    void persistsAndReadsBack() {
        UUID event = UUID.randomUUID();
        Notification saved = notifications.save(
            notification(ALICE, NotificationType.ORDER_CONFIRMED,
                NotificationChannel.IN_APP, Instant.now(), event));

        Notification found = notifications.findById(saved.getId()).orElseThrow();

        assertThat(found.getCustomerId()).isEqualTo(ALICE);
        assertThat(found.getType()).isEqualTo(NotificationType.ORDER_CONFIRMED);
        assertThat(found.getChannel()).isEqualTo(NotificationChannel.IN_APP);
        assertThat(found.getSourceEventId()).isEqualTo(event);
        assertThat(found.getRecipient().email()).isEqualTo("probe@example.com");
        assertThat(found.getRenderedSubject()).isEqualTo("Your order is confirmed");
        /* The varying part survives the round trip as a map. */
        assertThat(found.getPayload()).containsEntry("orderNumber", "MS-20261126-0001");
    }

    @Test
    @DisplayName("queries per customer, newest first")
    void queriesPerCustomerNewestFirst() {
        Instant now = Instant.now();
        notifications.save(notification(ALICE, NotificationType.ORDER_CREATED,
            NotificationChannel.IN_APP, now.minus(3, ChronoUnit.HOURS), UUID.randomUUID()));
        notifications.save(notification(ALICE, NotificationType.ORDER_SHIPPED,
            NotificationChannel.IN_APP, now.minus(1, ChronoUnit.HOURS), UUID.randomUUID()));
        notifications.save(notification(ALICE, NotificationType.PAYMENT_SUCCEEDED,
            NotificationChannel.IN_APP, now.minus(2, ChronoUnit.HOURS), UUID.randomUUID()));
        /* Bob's, which must not appear in Alice's list. */
        notifications.save(notification(BOB, NotificationType.ORDER_CREATED,
            NotificationChannel.IN_APP, now, UUID.randomUUID()));

        Page<Notification> page = notifications.findByCustomerIdOrderByCreatedAtDesc(
            ALICE, PageRequest.of(0, 10));

        /*
         * THE ORDER IS THE ASSERTION, not the contents. `findByCustomerId`
         * without the OrderBy clause compiles, runs, returns these same three
         * documents, and breaks "newest first" with nothing raised — MongoDB's
         * natural order is insertion-ish and not a guarantee. So the types are
         * checked in sequence rather than as a set.
         */
        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(page.getContent())
            .extracting(Notification::getType)
            .containsExactly(
                NotificationType.ORDER_SHIPPED,
                NotificationType.PAYMENT_SUCCEEDED,
                NotificationType.ORDER_CREATED);
    }

    @Test
    @DisplayName("paginates without losing the ordering")
    void paginates() {
        Instant now = Instant.now();
        for (int i = 0; i < 5; i++) {
            notifications.save(notification(ALICE, NotificationType.ORDER_CREATED,
                NotificationChannel.IN_APP, now.minus(i, ChronoUnit.HOURS), UUID.randomUUID()));
        }

        Page<Notification> first = notifications.findByCustomerIdOrderByCreatedAtDesc(
            ALICE, PageRequest.of(0, 2));
        Page<Notification> second = notifications.findByCustomerIdOrderByCreatedAtDesc(
            ALICE, PageRequest.of(1, 2));

        assertThat(first.getTotalElements()).isEqualTo(5);
        assertThat(first.getTotalPages()).isEqualTo(3);
        /* Page 2 continues where page 1 stopped, rather than restarting. */
        assertThat(second.getContent().get(0).getCreatedAt())
            .isBefore(first.getContent().get(1).getCreatedAt());
    }

    // =====================================================================
    // idempotency — the one server-side guarantee
    // =====================================================================

    @Test
    @DisplayName("REFUSES a second notification for the same source event")
    void refusesADuplicateSourceEvent() {
        UUID event = UUID.randomUUID();
        notifications.save(notification(ALICE, NotificationType.ORDER_CONFIRMED,
            NotificationChannel.EMAIL, Instant.now(), event));

        /*
         * TASK-113's expected result, enforced by the server rather than by the
         * consumer: "placing an order produces exactly one notification, even
         * if the event is redelivered". The same pattern as
         * `inventory_transactions` and `audit_logs.source_event_id` — record
         * the event id, let a unique index reject the redelivery.
         */
        assertThatThrownBy(() -> notifications.save(
            notification(BOB, NotificationType.ORDER_CREATED,
                NotificationChannel.IN_APP, Instant.now(), event)))
            .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);

        assertThat(notifications.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("the idempotency lookup finds the original, so a consumer can skip")
    void findsTheOriginalBySourceEvent() {
        UUID event = UUID.randomUUID();
        Notification first = notifications.save(notification(ALICE,
            NotificationType.ORDER_CONFIRMED, NotificationChannel.EMAIL, Instant.now(), event));

        assertThat(notifications.findBySourceEventId(event))
            .get()
            .extracting(Notification::getId)
            .isEqualTo(first.getId());
        assertThat(notifications.findBySourceEventId(UUID.randomUUID())).isEmpty();
    }

    // =====================================================================
    // read state — the field the recorded schema did not have
    // =====================================================================

    @Test
    @DisplayName("is unread when readAt is null, and counts per customer")
    void countsUnread() {
        Instant now = Instant.now();
        Notification one = notifications.save(notification(ALICE,
            NotificationType.ORDER_CREATED, NotificationChannel.IN_APP, now, UUID.randomUUID()));
        notifications.save(notification(ALICE, NotificationType.ORDER_SHIPPED,
            NotificationChannel.IN_APP, now, UUID.randomUUID()));
        notifications.save(notification(BOB, NotificationType.ORDER_CREATED,
            NotificationChannel.IN_APP, now, UUID.randomUUID()));

        assertThat(notifications.countByCustomerIdAndReadAtIsNull(ALICE)).isEqualTo(2);

        one.markRead(now);
        notifications.save(one);

        assertThat(notifications.countByCustomerIdAndReadAtIsNull(ALICE)).isEqualTo(1);
        /* Bob's count is untouched — the badge is per recipient. */
        assertThat(notifications.countByCustomerIdAndReadAtIsNull(BOB)).isEqualTo(1);
    }

    @Test
    @DisplayName("marking read is idempotent, so the first read time survives a second call")
    void markReadIsIdempotent() {
        Instant first = Instant.now().minus(1, ChronoUnit.HOURS);
        Notification saved = notifications.save(notification(ALICE,
            NotificationType.ORDER_CREATED, NotificationChannel.IN_APP, first, UUID.randomUUID()));

        saved.markRead(first);
        saved.markRead(Instant.now());

        /*
         * A double-tapped UI must not move the timestamp. Not hypothetical for
         * this project — v11.36 records both wishlist writes answering 404 for
         * an item already gone, which is the same double-click reaching the
         * server twice.
         */
        assertThat(saved.getReadAt()).isEqualTo(first);
    }

    @Test
    @DisplayName("READ STATE IS NOT DELIVERY STATE — a FAILED email is not thereby unread")
    void readStateIsSeparateFromDeliveryState() {
        Notification email = notifications.save(notification(ALICE,
            NotificationType.PAYMENT_FAILED, NotificationChannel.EMAIL,
            Instant.now(), UUID.randomUUID()));

        email.markFailed("SMTP timeout");
        notifications.save(email);

        /*
         * THE REASON `readAt` EXISTS RATHER THAN REUSING `status`. Conflating
         * them breaks both directions: a FAILED email would read as unread
         * forever, and marking an in-app notification read would tell TASK-114's
         * retry worker that a delivery had succeeded.
         */
        Notification found = notifications.findById(email.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(NotificationStatus.FAILED);
        assertThat(found.getAttempts()).isEqualTo(1);
        assertThat(found.getLastError()).isEqualTo("SMTP timeout");
        assertThat(found.getReadAt()).isNull();

        found.markRead(Instant.now());
        notifications.save(found);

        Notification reread = notifications.findById(email.getId()).orElseThrow();
        assertThat(reread.isRead()).isTrue();
        /* Still FAILED: reading it did not deliver it. */
        assertThat(reread.getStatus()).isEqualTo(NotificationStatus.FAILED);
    }

    // =====================================================================
    // the channel / delivery distinction
    // =====================================================================

    @Test
    @DisplayName("an IN_APP notification is SENT on creation; an EMAIL is PENDING")
    void statusIsDerivedFromTheChannel() {
        Notification inApp = notifications.save(notification(ALICE,
            NotificationType.ORDER_CREATED, NotificationChannel.IN_APP,
            Instant.now(), UUID.randomUUID()));
        Notification email = notifications.save(notification(ALICE,
            NotificationType.ORDER_CREATED, NotificationChannel.EMAIL,
            Instant.now(), UUID.randomUUID()));

        /*
         * An in-app notification exists in order to be read, so it is delivered
         * the moment it is written. An email is a job that has not run. Letting
         * a caller pass SENT for an email nobody sent is the mistake the
         * constructor prevents by deriving this.
         */
        assertThat(inApp.getStatus()).isEqualTo(NotificationStatus.SENT);
        assertThat(inApp.getSentAt()).isNotNull();
        assertThat(email.getStatus()).isEqualTo(NotificationStatus.PENDING);
        assertThat(email.getSentAt()).isNull();
    }

    @Test
    @DisplayName("the retry queue is oldest first, matching {status, createdAt}")
    void retryQueueIsOldestFirst() {
        Instant now = Instant.now();
        notifications.save(notification(ALICE, NotificationType.ORDER_CREATED,
            NotificationChannel.EMAIL, now.minus(1, ChronoUnit.HOURS), UUID.randomUUID()));
        notifications.save(notification(ALICE, NotificationType.ORDER_SHIPPED,
            NotificationChannel.EMAIL, now.minus(3, ChronoUnit.HOURS), UUID.randomUUID()));
        /* Already delivered, so not the worker's business. */
        notifications.save(notification(ALICE, NotificationType.ORDER_DELIVERED,
            NotificationChannel.IN_APP, now.minus(5, ChronoUnit.HOURS), UUID.randomUUID()));

        List<Notification> queue = notifications.findByStatusInAndCreatedAtLessThanEqualOrderByCreatedAtAsc(
            List.of(NotificationStatus.PENDING, NotificationStatus.FAILED),
            now, PageRequest.of(0, 10));

        assertThat(queue).hasSize(2);
        /* The one waiting longest comes first, or it starves. */
        assertThat(queue.get(0).getType()).isEqualTo(NotificationType.ORDER_SHIPPED);
        assertThat(queue.get(1).getType()).isEqualTo(NotificationType.ORDER_CREATED);
    }

    /**
     * THE BOUNDARY, DETERMINISTICALLY - TASK-177.
     *
     * <p>The sibling test above uses hour-old rows, so it passes whether the comparison is
     * strict or inclusive. This one pins the one instant where they differ.
     *
     * <p>CI found the strict version by accident: `EmailDeliveryTest` queues a notification and
     * runs a pass in the same breath, and on a runner fast enough to do both inside ONE
     * MILLISECOND - which is all the precision MongoDB stores - `createdAt` compared EQUAL to the
     * query instant, a strict `Before` excluded it, and the worker reported nothing to send. A
     * test that fails only on a fast machine reads exactly like a flake, so the boundary is
     * asserted here where no clock is involved.
     */
    @Test
    @DisplayName("a notification created in the query's own millisecond is still owed")
    void theQueueIncludesItsOwnBoundary() {
        Instant exactly = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        notifications.save(notification(ALICE, NotificationType.ORDER_CREATED,
            NotificationChannel.EMAIL, exactly, UUID.randomUUID()));

        List<Notification> queue = notifications.findByStatusInAndCreatedAtLessThanEqualOrderByCreatedAtAsc(
            List.of(NotificationStatus.PENDING, NotificationStatus.FAILED),
            exactly, PageRequest.of(0, 10));

        assertThat(queue)
            .as("createdAt == the query instant must still be owed; MongoDB stores "
                + "milliseconds, so a strict comparison drops a notification written in the "
                + "same millisecond as the pass (TASK-177)")
            .hasSize(1);
    }

    // =====================================================================
    // the document as stored
    // =====================================================================

    @Test
    @DisplayName("stores the field names database-design.md specifies")
    void storesTheSpecifiedFieldNames() {
        UUID event = UUID.randomUUID();
        notifications.save(notification(ALICE, NotificationType.ORDER_CONFIRMED,
            NotificationChannel.EMAIL, Instant.now(), event));

        org.bson.Document raw = mongo.getCollection("notifications")
            .find(new org.bson.Document("sourceEventId", event)).first();

        /*
         * ASSERTED ON THE RAW DOCUMENT, because the mapping is the thing that
         * can drift. `sourceEventId` carries an explicit @Field for exactly
         * this reason: the init script's unique index is on that key, so if a
         * rename moved the stored key the index would stop applying and every
         * duplicate would insert cleanly. Reading through the repository would
         * hide that — it maps both ways consistently even when the key is wrong.
         */
        assertThat(raw).isNotNull();
        assertThat(raw.keySet()).contains(
            "_id", "customerId", "channel", "type", "status", "recipient",
            "payload", "renderedSubject", "renderedBody", "attempts",
            "sourceEventId", "createdAt");
        /* Enums stored as their names, so a document is readable in a shell. */
        assertThat(raw.getString("type")).isEqualTo("ORDER_CONFIRMED");
        assertThat(raw.getString("channel")).isEqualTo("EMAIL");
    }

    /**
     * THE UP HALF of the health assertion NotificationSkeletonTest can only
     * check in the negative.
     *
     * That test points at `localhost:1` and asserts 503/DOWN with `mongo`
     * named; this one has a real server, so it is the only place UP can be
     * proved. Both matter: the pair is what shows the indicator reflects
     * reachability rather than always answering the same thing — an indicator
     * stuck on UP would make `start-all.sh`'s readiness wait meaningless.
     */
    @Test
    @DisplayName("reports healthy once its datastore is actually reachable")
    void reportsHealthyWithARealDatastore() throws Exception {
        mockMvc.perform(get("/actuator/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"))
            .andExpect(jsonPath("$.components.mongo.status").value("UP"));
    }

    @Test
    @DisplayName("the three indexes from the init script are the ones that exist")
    void theIndexesExist() {
        List<String> keys = new java.util.ArrayList<>();
        mongo.getCollection("notifications").listIndexes()
            .forEach(index -> keys.add(index.get("key").toString()));

        /*
         * This proves the indexes WORK, not that the init script creates them —
         * a plain `mongo:8` container never runs `docker-entrypoint-initdb.d`.
         * The script is still the single definition; `@BeforeEach` recreates
         * the same three so a divergence shows up side by side.
         */
        assertThat(keys).anySatisfy(k -> assertThat(k).contains("customerId").contains("createdAt"));
        assertThat(keys).anySatisfy(k -> assertThat(k).contains("status").contains("createdAt"));
        assertThat(keys).anySatisfy(k -> assertThat(k).contains("sourceEventId"));
    }
}
