package com.ministore.common.outbox;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/**
 * The relay's view of the outbox.
 *
 * ONE COPY, SHARED BY FOUR SERVICES — TASK-202. The four it replaces were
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
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /** Oldest first, so events for one aggregate keep their order. Uses the partial index. */
    List<OutboxEvent> findByPublishedAtIsNullOrderByCreatedAtAsc(Limit limit);
}
