package com.ministore.notification.service;

import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationChannel;
import com.ministore.notification.repository.NotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What a shopper can do with their own notifications — TASK-115.
 *
 * ---------------------------------------------------------------------------
 * EVERY METHOD TAKES THE CUSTOMER ID, AND THAT IS THE AUTHORIZATION.
 * ---------------------------------------------------------------------------
 * The id comes from the token subject, never from the path or the body. Even
 * `markRead`, which does take a notification id, scopes the update by customer
 * — so a shopper passing somebody else's id changes nothing and is told
 * nothing, rather than being told "not yours", which would confirm it exists.
 *
 * ---------------------------------------------------------------------------
 * ONLY IN-APP NOTIFICATIONS ARE LISTED.
 * ---------------------------------------------------------------------------
 * TASK-114 made one event produce two documents, and the EMAIL one is a
 * DELIVERY RECORD, not a message in the shopper's list. Returning both would
 * show every notification twice, with the duplicate carrying a PENDING or
 * FAILED status that means nothing to a customer — "your order has shipped
 * (failed)" is worse than not showing it.
 *
 * The email row stays queryable for support; it is simply not what this API
 * is for.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    /** The biggest page a caller may ask for. */
    private static final int MAX_PAGE_SIZE = 100;

    private final NotificationRepository notifications;

    public NotificationService(NotificationRepository notifications) {
        this.notifications = notifications;
    }

    /**
     * One page of the shopper's own notifications, newest first.
     *
     * The size is CLAMPED rather than rejected. A client asking for 10,000 is
     * not attacking anything — it is a default someone forgot to change — and
     * a 400 would break a page that works everywhere else. The ceiling is what
     * stops one request reading the whole collection into memory.
     */
    public Page<Notification> list(UUID customerId, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        return notifications.findByCustomerIdAndChannelOrderByCreatedAtDesc(
            customerId, NotificationChannel.IN_APP, PageRequest.of(safePage, safeSize));
    }

    /** How many the shopper has not opened. The badge on the bell. */
    public long unreadCount(UUID customerId) {
        return notifications.countByCustomerIdAndChannelAndReadAtIsNull(
            customerId, NotificationChannel.IN_APP);
    }

    /**
     * Mark one as read.
     *
     * @return true when something changed. False covers both "already read"
     *         and "not yours or no such thing", deliberately: the caller is a
     *         UI updating a badge, and neither case is an error it can act on.
     *         Distinguishing them would leak whether a notification exists.
     */
    public boolean markRead(UUID customerId, UUID notificationId) {
        return notifications.findById(notificationId)
            .filter(n -> n.getCustomerId().equals(customerId))
            .filter(n -> !n.isRead())
            .map(n -> {
                n.markRead(Instant.now());
                notifications.save(n);
                return true;
            })
            .orElse(false);
    }

    /**
     * Mark everything unread as read.
     *
     * @return how many changed, so a UI can tell "cleared 12" from "there was
     *         nothing to clear" without a second request.
     */
    public long markAllRead(UUID customerId) {
        List<Notification> unread = notifications
            .findByCustomerIdAndChannelAndReadAtIsNull(customerId, NotificationChannel.IN_APP);

        if (unread.isEmpty()) {
            return 0;
        }

        Instant now = Instant.now();
        unread.forEach(n -> n.markRead(now));
        notifications.saveAll(unread);

        log.info("Marked {} notifications read for customer {}", unread.size(), customerId);
        return unread.size();
    }
}
