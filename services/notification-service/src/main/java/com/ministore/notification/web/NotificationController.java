package com.ministore.notification.web;

import com.ministore.common.web.PageResponse;
import com.ministore.notification.domain.Notification;
import com.ministore.notification.service.NotificationService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The shopper's own notifications — TASK-115.
 *
 * ---------------------------------------------------------------------------
 * `/me/`, SO THERE IS NO CUSTOMER ID TO SUBSTITUTE.
 * ---------------------------------------------------------------------------
 * Every endpoint reads the customer from the token subject. payment-service
 * needed an explicit ownership check because its paths carry an `{orderId}`;
 * here the only id in a path is a notification's, and `NotificationService`
 * scopes that update by customer so a foreign one matches nothing.
 *
 * That is the stronger arrangement: a check you cannot forget beats a check
 * you have to remember.
 *
 * ---------------------------------------------------------------------------
 * FOUR ENDPOINTS, WHICH IS WHAT THE TASK NAMES.
 * ---------------------------------------------------------------------------
 * List with pagination, unread count, mark one read, mark all read. The
 * expected result is that a client notification UI can be driven entirely by
 * these, so the count is a separate endpoint rather than a field on the list:
 * a bell badge is rendered on every page and must not require fetching a page
 * of notifications to display.
 */
@RestController
@RequestMapping("/api/v1/me/notifications")
public class NotificationController {

    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    /**
     * What the shopper sees. NOT the whole document.
     *
     * `payload`, `sourceEventId`, `attempts` and `lastError` are deliberately
     * absent: they are operational detail, and `sourceEventId` in particular
     * would expose this system's internal event identifiers to a browser for
     * no benefit. The status is omitted too — an in-app notification is SENT
     * the moment it is written, so it carries no information.
     */
    public record NotificationResponse(
        UUID id,
        String type,
        String subject,
        String body,
        boolean read,
        Instant createdAt
    ) {
        static NotificationResponse of(Notification notification) {
            return new NotificationResponse(
                notification.getId(),
                notification.getType().name(),
                notification.getRenderedSubject(),
                notification.getRenderedBody(),
                notification.isRead(),
                notification.getCreatedAt());
        }
    }

    /** The bell badge. */
    public record UnreadCountResponse(long unread) {
    }

    /** How many `markAllRead` actually changed. */
    public record MarkedResponse(long marked) {
    }

    @GetMapping
    public ResponseEntity<PageResponse<NotificationResponse>> list(
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size,
        @AuthenticationPrincipal Jwt customer) {

        Page<Notification> found = notifications.list(customerOf(customer), page, size);

        List<NotificationResponse> content = found.getContent().stream()
            .map(NotificationResponse::of)
            .toList();

        return ResponseEntity.ok(PageResponse.of(content,
            found.getNumber(), found.getSize(), found.getTotalElements()));
    }

    @GetMapping("/unread-count")
    public ResponseEntity<UnreadCountResponse> unreadCount(@AuthenticationPrincipal Jwt customer) {
        return ResponseEntity.ok(
            new UnreadCountResponse(notifications.unreadCount(customerOf(customer))));
    }

    /**
     * Mark one read.
     *
     * **200 whether or not anything changed**, with `marked` saying which.
     * Already-read and not-yours are the same answer deliberately: a 404 for
     * the second would confirm which ids exist, and the caller is a UI
     * updating a badge rather than something that can act on the difference.
     *
     * PUT rather than PATCH because it is idempotent and sets a known state;
     * calling it twice leaves the same result, which `markRead` guarantees by
     * keeping the FIRST timestamp.
     */
    @PutMapping("/{id}/read")
    public ResponseEntity<MarkedResponse> markRead(@PathVariable UUID id,
                                                   @AuthenticationPrincipal Jwt customer) {
        boolean changed = notifications.markRead(customerOf(customer), id);
        return ResponseEntity.ok(new MarkedResponse(changed ? 1 : 0));
    }

    @PutMapping("/read")
    public ResponseEntity<MarkedResponse> markAllRead(@AuthenticationPrincipal Jwt customer) {
        return ResponseEntity.ok(
            new MarkedResponse(notifications.markAllRead(customerOf(customer))));
    }

    /** The subject claim is the customer id, as every customer endpoint reads it. */
    private static UUID customerOf(Jwt customer) {
        return UUID.fromString(customer.getSubject());
    }
}
