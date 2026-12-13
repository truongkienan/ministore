package com.ministore.notification.repository;

import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationChannel;
import com.ministore.notification.domain.NotificationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Reading and writing notifications — TASK-112.
 *
 * EVERY QUERY HERE IS SERVED BY AN INDEX THAT ALREADY EXISTS, and that is not a
 * coincidence — `infra/mongo/init/01-create-user-and-indexes.js` created all
 * three from `database-design.md`'s specification, so this interface is written
 * to them rather than the other way round:
 *
 * <ul>
 *   <li>{@code {customerId: 1, createdAt: -1}} — the customer's list, and the
 *       unread count, which filters the same prefix.</li>
 *   <li>{@code {status: 1, createdAt: 1}} — TASK-114's retry worker, oldest
 *       first.</li>
 *   <li>{@code {sourceEventId: 1}} unique — idempotency, used by the lookup
 *       below and enforced by the server regardless.</li>
 * </ul>
 *
 * THE METHOD NAMES ARE LOAD-BEARING. Spring Data derives the query from them,
 * so {@code findByCustomerIdOrderByCreatedAtDesc} is not a label — a typo in
 * the property name is a startup failure, which is the good case. The bad case
 * is a name that parses to a DIFFERENT valid query: dropping
 * {@code OrderByCreatedAtDesc} leaves a method that compiles, runs, returns the
 * right documents in an unspecified order, and breaks "newest first" with
 * nothing raised. A test asserts the order rather than the call.
 */
public interface NotificationRepository extends MongoRepository<Notification, UUID> {

    /**
     * The customer's notification list — TASK-115's main read.
     *
     * NEWEST FIRST IS IN THE METHOD NAME, NOT LEFT TO THE CALLER. A `Pageable`
     * can carry its own sort, and if one does it wins over this clause — so the
     * caller must pass an UNSORTED page request. Encoding the order here means
     * a caller who forgets still gets the documented behaviour instead of
     * MongoDB's natural order, which is insertion-ish and not a guarantee.
     */
    Page<Notification> findByCustomerIdOrderByCreatedAtDesc(UUID customerId, Pageable pageable);

    /**
     * The unread badge — TASK-115's "unread count".
     *
     * `readAt == null` is the definition of unread, and a COUNT rather than a
     * fetch because the badge needs a number: loading a customer's whole
     * history to call `.size()` on it is the version of this that works in
     * development and falls over for the customer who has four hundred.
     */
    long countByCustomerIdAndReadAtIsNull(UUID customerId);

    /**
     * Every unread one for a customer — TASK-115's "mark all as read".
     *
     * Returns the documents rather than issuing an update, because the service
     * layer owns the timestamp: `markRead` is idempotent and skips anything
     * already read, so a bulk `$set` would overwrite earlier read times for
     * anything that slipped in between. TASK-115 may decide the bulk update is
     * worth that; this leaves the choice open rather than making it here.
     */
    List<Notification> findByCustomerIdAndReadAtIsNull(UUID customerId);

    /**
     * The idempotency lookup — TASK-113's "exactly one notification, even if
     * the event is redelivered".
     *
     * THE UNIQUE INDEX IS THE GUARANTEE; THIS IS THE COURTESY. Checking before
     * inserting narrows the race but cannot close it — two consumers can both
     * find nothing and both insert, and only the index decides. So TASK-113
     * must still catch the duplicate-key error rather than trusting this
     * answer, which is the same discipline `inventory_transactions` needs
     * against its unique constraint.
     */
    /**
     * One page of a customer's IN-APP notifications, newest first — TASK-115.
     *
     * CHANNEL-SCOPED, unlike the unfiltered method above it. TASK-114 made one
     * event produce two documents, and the EMAIL one is a delivery record
     * rather than a message in the shopper's list. Without the filter every
     * notification would appear twice, the duplicate carrying a PENDING or
     * FAILED status that means nothing to a customer.
     *
     * Served by the `(customerId, createdAt desc)` index; `channel` is a cheap
     * filter on top of a small result set rather than a reason to widen it.
     */
    Page<Notification> findByCustomerIdAndChannelOrderByCreatedAtDesc(
        UUID customerId, NotificationChannel channel, Pageable pageable);

    /** The unread badge — TASK-115. Channel-scoped for the reason above. */
    long countByCustomerIdAndChannelAndReadAtIsNull(
        UUID customerId, NotificationChannel channel);

    /** Everything still unread, for mark-all-as-read — TASK-115. */
    List<Notification> findByCustomerIdAndChannelAndReadAtIsNull(
        UUID customerId, NotificationChannel channel);

    Optional<Notification> findBySourceEventId(UUID sourceEventId);

    /**
     * The retry worker's queue — TASK-114.
     *
     * OLDEST FIRST, matching `{status: 1, createdAt: 1}`'s ascending second
     * key: a notification that has been waiting longest is the one most worth
     * sending, and a descending scan would starve it.
     *
     * LESS-THAN-OR-EQUAL, NOT LESS-THAN, AND THE DIFFERENCE IS A REAL DEFECT THAT CI FOUND
     * (TASK-177). MongoDB stores a date at MILLISECOND precision, so a notification written
     * and a pass run in the same millisecond compare EQUAL - and a strict `Before` excluded
     * it. The queue then came back empty, the worker returned without sending, and
     * `EmailDeliveryTest` failed with "zero interactions" on a runner fast enough to do both
     * inside one millisecond.
     *
     * The predicate was also doing no work: nothing in this service creates a future-dated
     * notification, so every row already satisfies it. Inclusive keeps whatever guard against
     * a future date was intended and drops the boundary case that was never intended.
     */
    List<Notification> findByStatusInAndCreatedAtLessThanEqualOrderByCreatedAtAsc(
        List<NotificationStatus> statuses, Instant before, Pageable pageable);
}
