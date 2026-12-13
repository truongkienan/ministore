package com.ministore.common.outbox;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The relay's view of the outbox.
 *
 * ONE COPY, SHARED BY FIVE SERVICES — TASK-202. The four it replaced were
 * BYTE-IDENTICAL apart from their package declaration and their import of
 * OutboxEvent. TASK-202's description calls the duplication a "trio"; this
 * interface was a fourth, and the easiest of them.
 *
 * Each service still queries its OWN `outbox_events` table in its own database.
 * A shared interface is resolved per service against that service's
 * EntityManager, so nothing here reaches another service's rows.
 *
 * REQUIRES @EnableJpaRepositories IN EVERY SERVICE THAT USES IT, listing both
 * the service's own package and this one — see the note on each application
 * class. Boot's default scan starts at the application package and would never
 * find this interface, and declaring the annotation replaces that default
 * rather than extending it.
 *
 * THE CLAIM IS PER-AGGREGATE, NOT PER-ROW — TASK-216, and the distinction is
 * the whole point of that task. See {@link #claimAggregates}.
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Claims up to {@code aggregates} whole aggregates for this transaction,
     * returning their ids; skips any aggregate another replica holds.
     *
     * WHY AGGREGATES AND NOT ROWS. TASK-216 proposed
     * `SELECT ... FOR UPDATE SKIP LOCKED` on the ROWS of the old
     * `findByPublishedAtIsNullOrderByCreatedAtAsc` claim, which does let two
     * replicas take disjoint batches — and which does NOT preserve the ordering
     * the claim exists to protect. Measured against PostgreSQL 17 with the old
     * shape: replica A locks an aggregate's event at t1, and replica B's very
     * next claim is handed THE SAME AGGREGATE's event at t3. Both then publish
     * concurrently, and Kafka's partition order is the order of the send()
     * calls, so the newer event can reach the topic first. The aggregateId key
     * puts them in one partition and does nothing about which arrives first.
     *
     * Idempotency cannot rescue that. Every consumer here is idempotent on
     * eventId (TASK-149), and an out-of-order older event is a DIFFERENT event,
     * so it is accepted and applied — late.
     *
     * HOW THE AGGREGATE LOCK IS BUILT OUT OF A ROW LOCK. There is no
     * "lock an aggregate" in PostgreSQL, and `FOR UPDATE` is rejected outright
     * with GROUP BY or DISTINCT, so the aggregate cannot be the unit of the
     * query. Instead this locks exactly one row per aggregate — the oldest
     * unpublished one — and treats it as the aggregate's claim token. The
     * NOT EXISTS makes that row unique, so a replica that cannot lock it cannot
     * see the aggregate at all: there is no second candidate row to fall
     * through to. SKIP LOCKED is what turns "another replica holds it" into
     * "skip it" rather than "wait for it".
     *
     * THE ROW VALUE (created_at, id) IS LOAD-BEARING, NOT TIDINESS. Two events
     * of one aggregate are written in a single transaction by
     * {@code Instant.now()}, which is not guaranteed to advance between them.
     * Comparing created_at alone would make BOTH rows "the oldest", both would
     * be returned, and SKIP LOCKED would hand one to each of two replicas —
     * reintroducing the exact defect. (created_at, id) is a total order because
     * id is a UUIDv7. Measured: with two same-timestamp rows the claim returns
     * one, and the created_at-only form returns two.
     *
     * ACCEPTED COST: a replica can idle while another works through one busy
     * aggregate, because an aggregate is never split across replicas. That is
     * the trade this task is — throughput for order — and it is the right way
     * round, since the system has no throughput problem and a reordered
     * OrderConfirmed before OrderCreated is unrecoverable.
     *
     * REVERSAL TRIGGER: a single aggregate producing events faster than one
     * replica can publish them. The fix then is not a row-level claim, it is
     * fewer events per aggregate.
     *
     * NATIVE, because this cannot be expressed as a derived method and JPQL has
     * no FOR UPDATE SKIP LOCKED. @Lock(PESSIMISTIC_WRITE) plus a jakarta
     * javax.persistence.lock.timeout hint is the portable half of it, and there
     * is no portable SKIP LOCKED — without which the second replica BLOCKS on
     * the first instead of moving to the next aggregate, which is a different
     * and quieter failure: it works, and it scales to exactly one replica.
     */
    @Query(value = """
        SELECT o.aggregate_id
          FROM outbox_events o
         WHERE o.published_at IS NULL
           AND NOT EXISTS (SELECT 1
                             FROM outbox_events i
                            WHERE i.aggregate_id = o.aggregate_id
                              AND i.published_at IS NULL
                              AND (i.created_at, i.id) < (o.created_at, o.id))
         ORDER BY o.created_at, o.id
         LIMIT :aggregates
         FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    List<UUID> claimAggregates(@Param("aggregates") int aggregates);

    /**
     * Every unpublished row of the claimed aggregates, oldest first.
     *
     * Takes no lock, and needs none: the caller already owns these aggregates
     * for the duration of the transaction, so no other replica is reading them.
     *
     * ORDERED BY (created_at, id) FOR THE SAME REASON THE CLAIM IS. Within one
     * aggregate a tie on created_at would otherwise publish in whatever order
     * the index returned, which is the per-aggregate reordering this task is
     * about — merely inside one replica instead of across two.
     *
     * The limit bounds the transaction rather than the work: a truncated
     * aggregate keeps its remaining rows for the next poll, which publishes
     * them after the ones already sent, so order survives the truncation.
     */
    List<OutboxEvent> findByPublishedAtIsNullAndAggregateIdInOrderByCreatedAtAscIdAsc(
        Collection<UUID> aggregateIds, Limit limit);
}
