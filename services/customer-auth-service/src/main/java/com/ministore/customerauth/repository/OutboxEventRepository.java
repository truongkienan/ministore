package com.ministore.customerauth.repository;

import com.ministore.customerauth.domain.OutboxEvent;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Oldest first, so an aggregate's events publish in the order they were
     * written. Backed by idx_outbox_events_unpublished, the partial index on
     * (created_at) WHERE published_at IS NULL — which stays small no matter how
     * many events have already gone out.
     */
    List<OutboxEvent> findByPublishedAtIsNullOrderByCreatedAtAsc(Limit limit);
}
