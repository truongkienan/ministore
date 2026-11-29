package com.ministore.order.service;

import com.ministore.common.security.CurrentUser;
import com.ministore.order.domain.OutboxAggregate;
import com.ministore.common.outbox.OutboxEvent;
import com.ministore.order.event.AuditEntryPayload;
import com.ministore.common.outbox.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Queues an audit entry in the caller's transaction, TASK-096 Stage B.
 *
 * Propagation.MANDATORY is the point, and it is the same reasoning
 * catalog-service's ProductEventPublisher records: this must run INSIDE the
 * caller's transaction, never its own. If it ever started a separate one, the
 * audit row could commit while the change rolled back — or the change could
 * commit with no audit row — which is exactly the dual-write failure the outbox
 * exists to prevent.
 *
 * MANDATORY makes that a startup-time or first-call error rather than a silent
 * inconsistency discovered during an investigation that depends on the trail
 * being complete.
 */
@Service
public class AuditWriter {

    private static final String AGGREGATE = OutboxAggregate.AUDIT.name();

    /**
     * The one event type this topic carries today. Named rather than inlined
     * because internal-identity's consumer switches on it, and a typo would
     * mean a record silently ignored at the far end.
     */
    public static final String ORDER_STATUS_CHANGED = "OrderStatusChanged";

    private final OutboxEventRepository outbox;
    private final ObjectMapper objectMapper;

    public AuditWriter(OutboxEventRepository outbox, ObjectMapper objectMapper) {
        this.outbox = outbox;
        this.objectMapper = objectMapper;
    }

    /**
     * Records a status change by whoever is on the current security context.
     *
     * @param internalNote the staff-only note, included in the audit because
     *                     that is where it belongs — audit_logs is staff-only by
     *                     construction, unlike the tracking timeline
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void orderStatusChanged(UUID orderId,
                                   String orderNumber,
                                   String fromStatus,
                                   String toStatus,
                                   String reason,
                                   String internalNote) {

        AuditEntryPayload payload = new AuditEntryPayload(
            // Null for a system action, which audit_logs.actor_id permits and
            // documents as meaning exactly that.
            CurrentUser.id().orElse(null),
            // The username claim the internal token carries. SYSTEM when there
            // is no token at all — a saga transition, say — because an audit row
            // with a blank actor is harder to read than one that says so.
            CurrentUser.claim("username").orElse("SYSTEM"),
            /*
             * UPPER_SNAKE — TASK-210. This was 'order.status.change', the only
             * lowercase dotted action in the system against ten UPPER_SNAKE ones
             * in internal-identity-service, which OWNS audit_logs. The
             * dashboard's audit filter is an EXACT match, so the inconsistency
             * made these rows unfindable rather than merely untidy: a staff
             * member who learned the convention anywhere else searched
             * ORDER_STATUS_CHANGE and got nothing.
             *
             * V5 renames the rows already written and adds a CHECK constraint,
             * so a future action in the old style now fails at the INSERT rather
             * than disappearing from the filter.
             */
            "ORDER_STATUS_CHANGE",
            OutboxAggregate.ORDER.name(),
            orderId.toString(),
            // Maps, not serialised strings — see the payload's own note on
            // double-encoding. The order number travels in BOTH states so an
            // audit row is readable without joining to an order that may since
            // have been cancelled or purged.
            before(orderNumber, fromStatus),
            after(orderNumber, toStatus, reason, internalNote),
            CurrentUser.ipAddress().orElse(null),
            CurrentUser.userAgent().orElse(null),
            Instant.now());

        outbox.save(new OutboxEvent(
            AGGREGATE, orderId, ORDER_STATUS_CHANGED,
            objectMapper.writeValueAsString(payload)));
    }

    private static Map<String, Object> before(String orderNumber, String status) {
        return Map.of("orderNumber", orderNumber, "status", status);
    }

    /**
     * Carries the reason AND the internal note, because "who changed this and
     * why" is the question the trail exists to answer, and the why lives in
     * those two fields. The note belongs here precisely because audit_logs is
     * staff-only by construction, unlike the tracking timeline that Stage A
     * split it away from.
     *
     * A HashMap rather than Map.of, because Map.of rejects null values and both
     * reason and internalNote are routinely null — Map.of would throw on the
     * common case.
     */
    private static Map<String, Object> after(String orderNumber, String status,
                                             String reason, String internalNote) {
        Map<String, Object> state = new java.util.HashMap<>();
        state.put("orderNumber", orderNumber);
        state.put("status", status);
        state.put("reason", reason);
        state.put("internalNote", internalNote);
        return state;
    }
}
