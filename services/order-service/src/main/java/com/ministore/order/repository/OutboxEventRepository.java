package com.ministore.order.repository;

import com.ministore.order.domain.OutboxEvent;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Oldest first, so events for one aggregate keep their order. Uses
     * idx_outbox_events_unpublished, the partial index on created_at WHERE
     * published_at IS NULL — which is why this stays fast as published rows
     * accumulate.
     */
    List<OutboxEvent> findByPublishedAtIsNullOrderByCreatedAtAsc(Limit limit);
}
