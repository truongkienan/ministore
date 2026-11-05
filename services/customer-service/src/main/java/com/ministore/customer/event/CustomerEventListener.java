package com.ministore.customer.event;

import com.ministore.customer.service.CustomerSetupService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * customer-events is owned and declared by customer-auth-service, so this
 * service declares no NewTopic bean — unlike inventory, which had to declare
 * order-events because its producer does not exist yet.
 *
 * The eventType null guard is here from the start. v6.8 records the defect it
 * prevents: ProductEventListener switched on a null eventType, which threw
 * outside the try, escaped the listener, and was retried ten times before the
 * error handler dropped the message.
 *
 * Idempotency is a database constraint, not application logic — which is what
 * kafka-events.md requires of every consumer, because outbox delivery is
 * at-least-once by design.
 */
@Component
public class CustomerEventListener {

    private static final Logger log = LoggerFactory.getLogger(CustomerEventListener.class);

    private final ObjectMapper objectMapper;
    private final CustomerSetupService setup;

    public CustomerEventListener(ObjectMapper objectMapper, CustomerSetupService setup) {
        this.objectMapper = objectMapper;
        this.setup = setup;
    }

    @KafkaListener(topics = "customer-events", groupId = "customer-service.customer-events")
    public void onCustomerEvent(String message) {
        // Not caught, as of TASK-203: a parse failure is parked in
        // customer-events.dlt rather than dropped. See cart-service's
        // OrderEventListener for the full reasoning.
        CustomerEventEnvelope envelope =
            objectMapper.readValue(message, CustomerEventEnvelope.class);

        String eventType = envelope.eventType();
        if (eventType == null) {
            log.error("Skipping customer event {} with no eventType", envelope.eventId());
            return;
        }

        CustomerRegisteredPayload payload = envelope.payload();
        if (payload == null || payload.customerId() == null) {
            log.error("Skipping {} with no customer id", eventType);
            return;
        }

        switch (eventType) {
            case "CustomerRegistered" -> setup.createIfAbsent(payload);
            default -> log.debug("Ignoring {} — only CustomerRegistered creates a profile",
                eventType);
        }
    }
}
