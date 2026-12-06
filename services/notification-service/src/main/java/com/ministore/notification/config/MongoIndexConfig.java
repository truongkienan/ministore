package com.ministore.notification.config;

import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * The `notifications` indexes, created by the application at startup —
 * TASK-113.
 *
 * ---------------------------------------------------------------------------
 * NOTHING IN src/main CREATED THESE UNTIL NOW, AND TASK-113's WHOLE GUARANTEE
 * RESTS ON ONE OF THEM.
 * ---------------------------------------------------------------------------
 * The unique index on `(sourceEventId, channel)` is what makes "exactly one
 * notification, even if the event is redelivered" true. Before this class it existed in two
 * places, and neither was the application:
 *
 * - `infra/mongo/init/01-create-user-and-indexes.js`, which Mongo runs **only
 *   when the data directory is empty**. It has run on this developer's
 *   container and would not run against a Mongo that already exists — a
 *   managed instance, or the StatefulSet Q-008 will decide on.
 * - `NotificationDocumentTest`, which creates all three by hand because a
 *   plain `mongo:8` container never ran the script.
 *
 * So the guarantee was an operator's to remember rather than the service's to
 * hold. A deployment onto fresh storage would have started cleanly, consumed
 * events, and written **duplicate notifications on every Kafka redelivery**,
 * with nothing failing and nothing to notice until a customer complained about
 * being emailed twice.
 *
 * ---------------------------------------------------------------------------
 * WHY NOT @Indexed ON THE ENTITY.
 * ---------------------------------------------------------------------------
 * `Notification`'s own comment explains it: Spring Data's auto-index creation
 * has defaulted to false since 3.0, so the annotations would be read by nobody.
 * Turning it back on is possible and is a worse answer — it creates indexes
 * implicitly on first use of each repository, which is harder to reason about
 * than a list in one place, and it gives no control over ordering or options.
 *
 * `createIndex` is idempotent in MongoDB: creating one that already exists with
 * the same specification is a no-op, so this is safe on every start. A
 * MISMATCHED specification raises, which is the right failure — it means the
 * deployed index is not the one the code expects, and silently continuing with
 * the wrong one is how a unique constraint turns out not to be unique.
 *
 * Kept deliberately identical to the init script's three, in the same order and
 * shape, so a divergence is visible by reading them side by side. The script
 * stays because it also creates the application user.
 *
 * ---------------------------------------------------------------------------
 * SWITCHABLE, AND ONLY ONE KIND OF TEST TURNS IT OFF.
 * ---------------------------------------------------------------------------
 * `NotificationSkeletonTest` points at `mongodb://localhost:1` on purpose —
 * the driver connects lazily, so a context that never queries starts fine, and
 * that is what lets the service's basic wiring be tested without a container.
 * Creating an index DOES query, so this would hang for thirty seconds and then
 * fail the context.
 *
 * `matchIfMissing = true` so the default is ON: a deployment that forgets to
 * set anything gets its indexes. Only a test file that has deliberately no
 * Mongo sets it false, and `NotificationDocumentTest` — which has a real
 * container — leaves it on and lets this class create the indexes it asserts
 * against. That is deliberate: the test used to create all three by hand, so
 * it was asserting against indexes IT had made rather than against the ones
 * the application makes.
 */
@ConditionalOnProperty(name = "ministore.notification.create-indexes",
    matchIfMissing = true)
@Component
public class MongoIndexConfig {

    private static final Logger log = LoggerFactory.getLogger(MongoIndexConfig.class);

    private final MongoTemplate mongo;

    public MongoIndexConfig(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    /**
     * On startup rather than in a `@PostConstruct`.
     *
     * `ApplicationReadyEvent` fires after the context is fully built, so a
     * failure here cannot be mistaken for a bean-wiring problem — and the
     * Kafka listeners are not consuming yet, so the index is in place before
     * the first event could need it.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void createIndexes() {
        var collection = mongo.getCollection("notifications");

        // The customer's own list, newest first.
        collection.createIndex(new Document("customerId", 1).append("createdAt", -1));

        // The delivery worker's queue: oldest pending first.
        collection.createIndex(new Document("status", 1).append("createdAt", 1));

        /*
         * THE ONE THAT MATTERS, AND IT GAINED A SECOND FIELD IN TASK-114.
         *
         * Kafka is at-least-once, so a redelivered event reaches the consumer
         * again as a matter of course; this index is what turns the second
         * write into a duplicate-key error the consumer can catch.
         *
         * TASK-113 keyed it on `sourceEventId` ALONE, which was right while
         * every notification was IN_APP. **TASK-114 makes one event produce
         * two documents** — an in-app message and an email — and the old index
         * would have rejected the second as a duplicate. So the key is
         * (sourceEventId, channel): still exactly one notification per event
         * PER CHANNEL, which is the property that was actually wanted.
         */
        dropSupersededSourceEventIndex(collection);

        collection.createIndex(
            Indexes.ascending("sourceEventId", "channel"),
            new IndexOptions().unique(true));

        log.info("Ensured the notifications indexes, including the unique "
            + "(sourceEventId, channel) index that makes event consumption idempotent");
    }

    /**
     * Remove TASK-113's single-field unique index, if this database still has
     * it.
     *
     * **Creating the compound index does NOT replace the old one.** Mongo
     * treats a different key pattern as a different index, so both would exist
     * and the single-field one would go on rejecting the second channel — the
     * failure would be a duplicate-key error on an index nobody was looking at.
     *
     * This is what a schema migration looks like without Flyway, which is the
     * cost `database-design.md` accepted when it chose MongoDB here. Idempotent
     * and tolerant: a fresh database has no such index, and saying so is not an
     * error.
     */
    private void dropSupersededSourceEventIndex(
        com.mongodb.client.MongoCollection<Document> collection) {

        try {
            collection.dropIndex(Indexes.ascending("sourceEventId"));
            log.info("Dropped the superseded single-field sourceEventId index; "
                + "(sourceEventId, channel) replaces it");
        } catch (com.mongodb.MongoCommandException e) {
            // IndexNotFound (27) is the normal case on a database created after
            // TASK-114, or one that has already been migrated.
            if (e.getErrorCode() != 27) {
                throw e;
            }
        }
    }
}
