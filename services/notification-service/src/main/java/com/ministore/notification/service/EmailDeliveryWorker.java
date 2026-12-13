package com.ministore.notification.service;

import com.ministore.notification.client.CustomerEmailClient;
import com.ministore.notification.domain.Notification;
import com.ministore.notification.domain.NotificationChannel;
import com.ministore.notification.domain.NotificationStatus;
import com.ministore.notification.repository.NotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.MailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Sending the emails the consumer queued — TASK-114.
 *
 * ---------------------------------------------------------------------------
 * A WORKER, NOT A SEND INSIDE THE CONSUMER, WHICH IS THE TASK'S OWN WORDING.
 * ---------------------------------------------------------------------------
 * TASK-114 asks for failures "retried and never blocking the consumer". Both
 * halves follow from this being a separate loop:
 *
 * - **Never blocking.** SMTP is a network call to a host this service does not
 *   own. Sending inside `DomainEventListener` would make Kafka consumption as
 *   slow as the mail server, and a mail outage would stall the topic — taking
 *   the IN_APP notifications down with it, which have nothing to do with mail.
 * - **Retried.** A failed send leaves a FAILED row with `attempts` incremented.
 *   The next pass picks it up again. Retry is just "the row is still there",
 *   which needs no scheduler, no queue and no state beyond what the document
 *   already carries.
 *
 * ---------------------------------------------------------------------------
 * `attempts` IS A CEILING, NOT A BACKOFF.
 * ---------------------------------------------------------------------------
 * After `maxAttempts` a row stops being retried. Without a ceiling, a
 * permanently bad address — a typo, a closed mailbox — is retried every pass
 * forever, and the log fills with the same failure until it hides the real
 * ones. The row stays FAILED with its `lastError`, which is the evidence.
 *
 * There is deliberately no exponential backoff. The queue is small and the
 * interval is already a minute; a backoff would add state to track for a
 * problem this service does not have yet.
 */
@ConditionalOnProperty(name = "ministore.notification.email.enabled",
    matchIfMissing = true)
@Component
public class EmailDeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(EmailDeliveryWorker.class);

    private final NotificationRepository notifications;
    private final CustomerEmailClient customers;
    private final MailSender mail;
    private final String from;
    private final int maxAttempts;
    private final int batchSize;

    public EmailDeliveryWorker(
        NotificationRepository notifications,
        CustomerEmailClient customers,
        MailSender mail,
        @org.springframework.beans.factory.annotation.Value("${ministore.notification.email.from}")
        String from,
        @org.springframework.beans.factory.annotation.Value("${ministore.notification.email.max-attempts:5}")
        int maxAttempts,
        @org.springframework.beans.factory.annotation.Value("${ministore.notification.email.batch-size:50}")
        int batchSize) {

        this.notifications = notifications;
        this.customers = customers;
        this.mail = mail;
        this.from = from;
        this.maxAttempts = maxAttempts;
        this.batchSize = batchSize;
    }

    /**
     * One pass over everything still owed.
     *
     * `fixedDelay` rather than `fixedRate`: a pass that takes longer than the
     * interval must not have the next one start on top of it. Two workers
     * draining the same rows would send some emails twice.
     */
    @Scheduled(fixedDelayString = "${ministore.notification.email.interval:60000}")
    public void deliverPending() {
        List<Notification> owed = notifications
            .findByStatusInAndCreatedAtLessThanEqualOrderByCreatedAtAsc(
                List.of(NotificationStatus.PENDING, NotificationStatus.FAILED),
                Instant.now(),
                PageRequest.of(0, batchSize));

        if (owed.isEmpty()) {
            return;
        }

        int sent = 0;
        for (Notification notification : owed) {
            if (deliver(notification)) {
                sent++;
            }
        }
        log.info("Email pass: {} of {} delivered", sent, owed.size());
    }

    /** @return true when an email actually went out. */
    boolean deliver(Notification notification) {
        if (notification.getChannel() != NotificationChannel.EMAIL) {
            /*
             * An IN_APP notification is SENT the moment it is written, so it
             * should never be in this queue. Skipping rather than failing: a
             * row in an unexpected state is not worth marking FAILED, which
             * would make it look like a delivery problem.
             */
            return false;
        }

        if (notification.getAttempts() >= maxAttempts) {
            // Already given up on; see the class comment on the ceiling.
            return false;
        }

        Optional<Notification.Recipient> to;
        try {
            to = notification.getRecipient() != null
                ? Optional.of(notification.getRecipient())
                : customers.lookup(notification.getCustomerId());

        } catch (RuntimeException unreachable) {
            // customer-service is down. Worth retrying, so it counts as an attempt.
            return fail(notification, "Could not resolve the recipient: "
                + unreachable.getClass().getSimpleName());
        }

        if (to.isEmpty()) {
            /*
             * No such customer, or no address on file. Recorded as an attempt
             * like any other, so the ceiling eventually stops it. An earlier
             * version jumped it straight to the ceiling to avoid five
             * pointless retries — which was a loop of markFailed() calls to
             * express "give up", and harder to read than the extra attempts
             * are expensive.
             */
            return fail(notification, "No email address for customer "
                + notification.getCustomerId());
        }

        notification.assignRecipient(to.get());

        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(to.get().email());
            message.setSubject(notification.getRenderedSubject());
            message.setText(notification.getRenderedBody());
            mail.send(message);

        } catch (RuntimeException e) {
            return fail(notification, e.getClass().getSimpleName() + ": " + e.getMessage());
        }

        notification.markSent(Instant.now());
        notifications.save(notification);
        log.info("Emailed notification {} to the customer's address", notification.getId());
        return true;
    }

    private boolean fail(Notification notification, String error) {
        notification.markFailed(error);
        notifications.save(notification);

        log.warn("Email for notification {} failed (attempt {} of {}): {}",
            notification.getId(), notification.getAttempts(), maxAttempts, error);
        return false;
    }
}
