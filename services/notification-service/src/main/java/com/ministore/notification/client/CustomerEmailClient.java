package com.ministore.notification.client;

import com.ministore.common.client.ServiceTokenClient;
import com.ministore.notification.domain.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Where to send a customer's email — TASK-114.
 *
 * ---------------------------------------------------------------------------
 * ASKED AT DELIVERY TIME, NOT AT CONSUME TIME.
 * ---------------------------------------------------------------------------
 * No event on either topic carries an email address; they name a `customerId`
 * and nothing more. The obvious place to resolve it is in the Kafka consumer,
 * right where the notification is created — and that is exactly what
 * TASK-114's "never blocking the consumer" rules out. customer-service being
 * slow or down would stall consumption of a topic that has nothing to do with
 * it, and the lag would spread to the in-app notifications too.
 *
 * So the consumer writes an EMAIL notification with a null recipient, and
 * `EmailDeliveryWorker` calls this when it is actually ready to send. A
 * failure here is one notification retried, not a consumer stuck.
 *
 * ---------------------------------------------------------------------------
 * A SERVICE TOKEN, BECAUSE THERE IS NO USER IN THE LOOP.
 * ---------------------------------------------------------------------------
 * Q-003 settled this: user-initiated work propagates the caller's token,
 * event-driven and background work uses a dedicated service token, and the
 * audit trail then names either a person or a service rather than nothing. A
 * scheduled worker draining a queue is as background as it gets.
 *
 * The token needs the `customer:read` scope. That permission has existed on
 * ORDER_MANAGER since Phase 4 and gained its first endpoint in TASK-205.
 */
public class CustomerEmailClient {

    private static final Logger log = LoggerFactory.getLogger(CustomerEmailClient.class);

    private final RestClient http;
    private final ServiceTokenClient tokens;

    public CustomerEmailClient(RestClient http, ServiceTokenClient tokens) {
        this.http = http;
        this.tokens = tokens;
    }

    /**
     * The customer's address, or empty when it cannot be determined.
     *
     * EMPTY RATHER THAN AN EXCEPTION for a customer that does not exist, so
     * the worker can tell "retry this later" from "this will never work". A
     * deleted customer would otherwise be retried forever.
     *
     * @throws RuntimeException when customer-service cannot be reached, which
     *         IS worth retrying — the distinction is the caller's to act on.
     */
    public Optional<Notification.Recipient> lookup(UUID customerId) {
        Map<?, ?> customer = http.get()
            .uri("/api/v1/internal/customers/{id}", customerId)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.currentToken())
            .retrieve()
            .onStatus(status -> status.value() == 404, (request, response) -> {
                // Swallowed deliberately; see the javadoc. body(Map) then yields null.
                log.warn("customer-service has no customer {}; nothing to email", customerId);
            })
            .body(Map.class);

        if (customer == null || customer.get("email") == null) {
            return Optional.empty();
        }

        String email = String.valueOf(customer.get("email"));
        String name = customer.get("fullName") == null
            ? null
            : String.valueOf(customer.get("fullName"));

        return email.isBlank()
            ? Optional.empty()
            : Optional.of(new Notification.Recipient(email, name));
    }
}
